package com.modlab.sandbox.engine.binder.loopback

internal data class DexProtoKey(val paramDescriptors: List<String>, val returnDescriptor: String) {
    val shorty: String = buildString(1 + paramDescriptors.size) {
        append(shortyChar(returnDescriptor))
        paramDescriptors.forEach { append(shortyChar(it)) }
    }

    private fun shortyChar(desc: String): Char = when (desc.first()) {
        'L', '[' -> 'L'
        else -> desc.first()
    }
}

internal data class DexFieldKey(val ownerDescriptor: String, val name: String, val typeDescriptor: String)

internal data class DexMethodKey(
    val ownerDescriptor: String,
    val name: String,
    val paramDescriptors: List<String>,
    val returnDescriptor: String,
)

/**
 * Constant-pool collector & strict DEX 035 sorter backing [DexBytecodeWriter].
 */
internal class DexConstantPool : DexIndexLookup {
    private val stringSet = LinkedHashSet<String>()
    private val typeSet = LinkedHashSet<String>()
    private val protoSet = LinkedHashSet<DexProtoKey>()
    private val fieldSet = LinkedHashSet<DexFieldKey>()
    private val methodSet = LinkedHashSet<DexMethodKey>()

    lateinit var strings: List<String>
    lateinit var types: List<String>
    lateinit var protos: List<DexProtoKey>
    lateinit var fields: List<DexFieldKey>
    lateinit var methods: List<DexMethodKey>

    private lateinit var stringIdxMap: Map<String, Int>
    private lateinit var typeIdxMap: Map<String, Int>
    private lateinit var protoIdxMap: Map<DexProtoKey, Int>
    private lateinit var fieldIdxMap: Map<DexFieldKey, Int>
    private lateinit var methodIdxMap: Map<DexMethodKey, Int>

    fun collectForSpecs(specs: List<StubClassSpec>) {
        specs.forEach(::collectSpecInternal)
        finalizeTables()
    }

    fun collectForSpec(spec: StubClassSpec) {
        collectSpecInternal(spec)
        finalizeTables()
    }

    private fun collectSpecInternal(spec: StubClassSpec) {
        addType(spec.classDescriptor)
        addType(spec.superDescriptor)
        addType(StubClassSpec.BRIDGE_TYPE_DESCRIPTOR)
        addType("Ljava/lang/Object;")
        addType("[Ljava/lang/Object;")

        addField(spec.classDescriptor, spec.bridgeFieldName, StubClassSpec.BRIDGE_TYPE_DESCRIPTOR)
        addMethod(
            StubClassSpec.BRIDGE_TYPE_DESCRIPTOR,
            "dispatch",
            listOf("I", "[Ljava/lang/Object;"),
            "Ljava/lang/Object;",
        )

        val superInitParams = spec.superInitParamDescriptor?.let { listOf(it) }.orEmpty()
        addMethod(spec.superDescriptor, "<init>", superInitParams, "V")
        addMethod(spec.classDescriptor, "<init>", emptyList(), "V")

        spec.methods.forEach { method ->
            addMethod(spec.classDescriptor, method.name, method.paramDescriptors, method.returnDescriptor)
            method.paramDescriptors.forEach { param ->
                DexMethodCodeEmitter.PRIMITIVE_BOXES[param]?.let { box ->
                    addMethod(box.boxDescriptor, "valueOf", listOf(box.primitiveDesc), box.boxDescriptor)
                }
            }
            DexMethodCodeEmitter.PRIMITIVE_BOXES[method.returnDescriptor]?.let { box ->
                addMethod(box.boxDescriptor, box.unboxMethodName, emptyList(), box.primitiveDesc)
            }
        }
        spec.enforcePermissionMethods.forEach { name ->
            addMethod(spec.classDescriptor, name, emptyList(), "V")
        }
    }

    private fun addType(desc: String) {
        typeSet.add(desc)
        stringSet.add(desc)
    }

    private fun addField(owner: String, name: String, type: String) {
        addType(owner)
        addType(type)
        stringSet.add(name)
        fieldSet.add(DexFieldKey(owner, name, type))
    }

    private fun addMethod(owner: String, name: String, params: List<String>, ret: String) {
        addType(owner)
        addType(ret)
        params.forEach(::addType)
        stringSet.add(name)
        val proto = DexProtoKey(params, ret)
        stringSet.add(proto.shorty)
        protoSet.add(proto)
        methodSet.add(DexMethodKey(owner, name, params, ret))
    }

    private fun finalizeTables() {
        strings = stringSet.sortedWith(UnsignedUtf8Comparator)
        stringIdxMap = strings.withIndex().associate { it.value to it.index }

        types = typeSet.sortedBy { stringIdxMap.getValue(it) }
        typeIdxMap = types.withIndex().associate { it.value to it.index }

        protos = protoSet.sortedWith { a, b -> compareProtos(a, b) }
        protoIdxMap = protos.withIndex().associate { it.value to it.index }

        fields = fieldSet.sortedWith(
            compareBy<DexFieldKey> { typeIdxMap.getValue(it.ownerDescriptor) }
                .thenBy { stringIdxMap.getValue(it.name) }
                .thenBy { typeIdxMap.getValue(it.typeDescriptor) },
        )
        fieldIdxMap = fields.withIndex().associate { it.value to it.index }

        methods = methodSet.sortedWith(
            compareBy<DexMethodKey> { typeIdxMap.getValue(it.ownerDescriptor) }
                .thenBy { stringIdxMap.getValue(it.name) }
                .thenBy { protoIdxMap.getValue(DexProtoKey(it.paramDescriptors, it.returnDescriptor)) },
        )
        methodIdxMap = methods.withIndex().associate { it.value to it.index }
    }

    private fun compareProtos(a: DexProtoKey, b: DexProtoKey): Int {
        val retCmp = typeIdxMap.getValue(a.returnDescriptor).compareTo(typeIdxMap.getValue(b.returnDescriptor))
        if (retCmp != 0) return retCmp
        val minSize = minOf(a.paramDescriptors.size, b.paramDescriptors.size)
        for (i in 0 until minSize) {
            val pCmp = typeIdxMap.getValue(a.paramDescriptors[i])
                .compareTo(typeIdxMap.getValue(b.paramDescriptors[i]))
            if (pCmp != 0) return pCmp
        }
        return a.paramDescriptors.size.compareTo(b.paramDescriptors.size)
    }

    fun stringIndex(value: String): Int = stringIdxMap.getValue(value)

    override fun typeIndex(descriptor: String): Int = typeIdxMap.getValue(descriptor)

    fun protoIndex(params: List<String>, ret: String): Int = protoIdxMap.getValue(DexProtoKey(params, ret))

    override fun fieldIndex(ownerDescriptor: String, name: String, typeDescriptor: String): Int =
        fieldIdxMap.getValue(DexFieldKey(ownerDescriptor, name, typeDescriptor))

    override fun methodIndex(
        ownerDescriptor: String,
        name: String,
        paramDescriptors: List<String>,
        returnDescriptor: String,
    ): Int = methodIdxMap.getValue(DexMethodKey(ownerDescriptor, name, paramDescriptors, returnDescriptor))

    private object UnsignedUtf8Comparator : Comparator<String> {
        override fun compare(a: String, b: String): Int {
            val ba = a.toByteArray(Charsets.UTF_8)
            val bb = b.toByteArray(Charsets.UTF_8)
            val limit = minOf(ba.size, bb.size)
            for (i in 0 until limit) {
                val cmp = (ba[i].toInt() and 0xFF) - (bb[i].toInt() and 0xFF)
                if (cmp != 0) return cmp
            }
            return ba.size - bb.size
        }
    }
}
