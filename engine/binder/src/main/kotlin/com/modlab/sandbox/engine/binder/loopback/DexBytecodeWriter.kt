package com.modlab.sandbox.engine.binder.loopback

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.Adler32

/**
 * Pure-Kotlin, zero-dependency DEX 035 binary writer emitting a concrete `IXxx$Stub` subclass.
 *
 * Produces strictly sorted DEX tables (`string_ids`, `type_ids`, `proto_ids`, `field_ids`,
 * `method_ids`, `class_data_item`) with valid SHA-1 signature and Adler32 checksum so ART's
 * `InMemoryDexClassLoader` loads the class directly without disk I/O or ART hooking.
 */
internal object DexBytecodeWriter {
    private val DEX_MAGIC = byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00)
    private const val HEADER_SIZE = 0x70
    private const val ENDIAN_CONSTANT = 0x12345678
    private const val NO_INDEX = -1
    private const val ACC_PUBLIC = 0x0001
    private const val ACC_CONSTRUCTOR = 0x10000

    private const val TYPE_HEADER_ITEM = 0x0000
    private const val TYPE_STRING_ID_ITEM = 0x0001
    private const val TYPE_TYPE_ID_ITEM = 0x0002
    private const val TYPE_PROTO_ID_ITEM = 0x0003
    private const val TYPE_FIELD_ID_ITEM = 0x0004
    private const val TYPE_METHOD_ID_ITEM = 0x0005
    private const val TYPE_CLASS_DEF_ITEM = 0x0006
    private const val TYPE_MAP_LIST = 0x1000
    private const val TYPE_TYPE_LIST = 0x1001
    private const val TYPE_CLASS_DATA_ITEM = 0x2000
    private const val TYPE_CODE_ITEM = 0x2001
    private const val TYPE_STRING_DATA_ITEM = 0x2002

    fun buildDex(spec: StubClassSpec): ByteArray = buildMultiClassDex(listOf(spec))

    fun buildMultiClassDex(specs: List<StubClassSpec>): ByteArray {
        require(specs.isNotEmpty()) { "At least one StubClassSpec is required" }
        val pool = DexConstantPool().apply { collectForSpecs(specs) }
        val compiledBySpec = specs.map { spec -> compileMethods(spec, pool) }
        return serializeDex(specs, pool, compiledBySpec)
    }

    private fun compileMethods(spec: StubClassSpec, pool: DexConstantPool): CompiledClassMethods {
        val superInitParams = spec.superInitParamDescriptor?.let { listOf(it) }.orEmpty()
        val superInitIdx = pool.methodIndex(spec.superDescriptor, "<init>", superInitParams, "V")
        val initIdx = pool.methodIndex(spec.classDescriptor, "<init>", emptyList(), "V")
        val initCode = DexMethodCodeEmitter.emitConstructor(superInitIdx, passNullArg = superInitParams.isNotEmpty())
        val directMethods = listOf(EncodedMethod(initIdx, ACC_PUBLIC or ACC_CONSTRUCTOR, initCode))

        val virtuals = ArrayList<EncodedMethod>(spec.methods.size + spec.enforcePermissionMethods.size)
        spec.methods.forEachIndexed { index, methodSpec ->
            val mid = pool.methodIndex(
                spec.classDescriptor,
                methodSpec.name,
                methodSpec.paramDescriptors,
                methodSpec.returnDescriptor,
            )
            val code = DexMethodCodeEmitter.emitForwardingMethod(
                methodIndex = index,
                spec = methodSpec,
                ownerDescriptor = spec.classDescriptor,
                bridgeFieldName = spec.bridgeFieldName,
                lookup = pool,
            )
            virtuals.add(EncodedMethod(mid, ACC_PUBLIC, code))
        }
        spec.enforcePermissionMethods.forEach { methodName ->
            val mid = pool.methodIndex(spec.classDescriptor, methodName, emptyList(), "V")
            virtuals.add(EncodedMethod(mid, ACC_PUBLIC, DexMethodCodeEmitter.emitNoOpVoid()))
        }
        virtuals.sortBy { it.methodIdx }
        return CompiledClassMethods(directMethods, virtuals)
    }

    private fun serializeDex(
        specs: List<StubClassSpec>,
        pool: DexConstantPool,
        compiledBySpec: List<CompiledClassMethods>,
    ): ByteArray {
        val stringIdsOff = HEADER_SIZE
        val typeIdsOff = stringIdsOff + pool.strings.size * 4
        val protoIdsOff = typeIdsOff + pool.types.size * 4
        val fieldIdsOff = protoIdsOff + pool.protos.size * 12
        val methodIdsOff = fieldIdsOff + pool.fields.size * 8
        val classDefsOff = methodIdsOff + pool.methods.size * 8
        val dataStart = align4(classDefsOff + specs.size * 32)

        val data = DexDataWriter(baseOffset = dataStart)
        val typeListOffsets = writeTypeLists(data, pool)
        val codeOffsets = writeCodeItems(data, compiledBySpec)
        val stringDataOffsets = writeStringDataItems(data, pool)
        val classDataLayout = writeClassDataItems(data, specs, pool, compiledBySpec, codeOffsets)
        val layout = SectionOffsets(
            stringIdsOff = stringIdsOff,
            typeIdsOff = typeIdsOff,
            protoIdsOff = protoIdsOff,
            fieldIdsOff = fieldIdsOff,
            methodIdsOff = methodIdsOff,
            classDefsOff = classDefsOff,
            classCount = specs.size,
            typeListStart = typeListOffsets.firstOffset,
            typeListCount = typeListOffsets.count,
            codeStart = codeOffsets.firstOffset,
            codeCount = codeOffsets.count,
            stringDataStart = stringDataOffsets.firstOffset,
            classDataStart = classDataLayout.firstOffset,
        )
        val mapOff = writeMapList(data = data, layout = layout, pool = pool)

        val fileSize = data.currentOffset()
        val buf = ByteBuffer.allocate(fileSize).order(ByteOrder.LITTLE_ENDIAN)
        writeHeader(buf, fileSize, dataStart, mapOff, layout, pool)
        writeIdTables(buf, specs, pool, stringDataOffsets.offsets, typeListOffsets.byProto, classDataLayout.offsets)
        buf.position(dataStart)
        buf.put(data.toByteArray())

        val bytes = buf.array()
        patchSignatureAndChecksum(bytes)
        return bytes
    }

    private fun writeTypeLists(data: DexDataWriter, pool: DexConstantPool): TypeListLayout {
        val byProto = IntArray(pool.protos.size)
        var firstOff = 0
        var count = 0
        pool.protos.forEachIndexed { idx, proto ->
            if (proto.paramDescriptors.isEmpty()) {
                byProto[idx] = 0
            } else {
                data.align4()
                val off = data.currentOffset()
                if (firstOff == 0) firstOff = off
                byProto[idx] = off
                count++
                data.writeInt(proto.paramDescriptors.size)
                proto.paramDescriptors.forEach { param -> data.writeShort(pool.typeIndex(param)) }
            }
        }
        return TypeListLayout(firstOff, count, byProto)
    }

    private fun writeCodeItems(data: DexDataWriter, compiledBySpec: List<CompiledClassMethods>): CodeItemLayout {
        val allMethods = compiledBySpec.flatMap { it.directMethods + it.virtualMethods }
        val offsets = HashMap<EncodedMethod, Int>(allMethods.size)
        var firstOff = 0
        allMethods.forEach { method ->
            data.align4()
            val off = data.currentOffset()
            if (firstOff == 0) firstOff = off
            offsets[method] = off
            val code = method.code
            data.writeShort(code.registersSize)
            data.writeShort(code.insSize)
            data.writeShort(code.outsSize)
            data.writeShort(0) // tries_size
            data.writeInt(0) // debug_info_off
            data.writeInt(code.insns.size)
            code.insns.forEach { unit -> data.writeShort(unit.toInt() and 0xFFFF) }
        }
        return CodeItemLayout(firstOff, allMethods.size, offsets)
    }

    private fun writeStringDataItems(data: DexDataWriter, pool: DexConstantPool): StringDataLayout {
        val offsets = IntArray(pool.strings.size)
        val firstOff = data.currentOffset()
        pool.strings.forEachIndexed { idx, text ->
            offsets[idx] = data.currentOffset()
            data.writeUleb128(text.length)
            val utf8 = text.toByteArray(Charsets.UTF_8)
            data.writeBytes(utf8)
            data.writeByte(0)
        }
        return StringDataLayout(firstOff, offsets)
    }

    private fun writeClassDataItems(
        data: DexDataWriter,
        specs: List<StubClassSpec>,
        pool: DexConstantPool,
        compiledBySpec: List<CompiledClassMethods>,
        codeLayout: CodeItemLayout,
    ): ClassDataLayout {
        val offsets = IntArray(specs.size)
        val firstOff = data.currentOffset()
        specs.forEachIndexed { idx, spec ->
            offsets[idx] = writeClassDataItem(data, spec, pool, compiledBySpec[idx], codeLayout)
        }
        return ClassDataLayout(firstOff, offsets)
    }

    private fun writeClassDataItem(
        data: DexDataWriter,
        spec: StubClassSpec,
        pool: DexConstantPool,
        compiled: CompiledClassMethods,
        codeLayout: CodeItemLayout,
    ): Int {
        val off = data.currentOffset()
        data.writeUleb128(0) // static_fields_size
        data.writeUleb128(1) // instance_fields_size
        data.writeUleb128(compiled.directMethods.size)
        data.writeUleb128(compiled.virtualMethods.size)

        val bridgeFieldIdx = pool.fieldIndex(
            spec.classDescriptor,
            spec.bridgeFieldName,
            StubClassSpec.BRIDGE_TYPE_DESCRIPTOR,
        )
        data.writeUleb128(bridgeFieldIdx)
        data.writeUleb128(ACC_PUBLIC)

        writeEncodedMethodList(data, compiled.directMethods, codeLayout.offsets)
        writeEncodedMethodList(data, compiled.virtualMethods, codeLayout.offsets)
        return off
    }

    private fun writeEncodedMethodList(
        data: DexDataWriter,
        methods: List<EncodedMethod>,
        codeOffsets: Map<EncodedMethod, Int>,
    ) {
        var prevIdx = 0
        methods.forEach { method ->
            data.writeUleb128(method.methodIdx - prevIdx)
            data.writeUleb128(method.accessFlags)
            data.writeUleb128(codeOffsets.getValue(method))
            prevIdx = method.methodIdx
        }
    }

    private fun writeMapList(data: DexDataWriter, layout: SectionOffsets, pool: DexConstantPool): Int {
        data.align4()
        val mapOff = data.currentOffset()
        val entries = mutableListOf(
            MapEntry(TYPE_HEADER_ITEM, 1, 0),
            MapEntry(TYPE_STRING_ID_ITEM, pool.strings.size, layout.stringIdsOff),
            MapEntry(TYPE_TYPE_ID_ITEM, pool.types.size, layout.typeIdsOff),
            MapEntry(TYPE_PROTO_ID_ITEM, pool.protos.size, layout.protoIdsOff),
            MapEntry(TYPE_FIELD_ID_ITEM, pool.fields.size, layout.fieldIdsOff),
            MapEntry(TYPE_METHOD_ID_ITEM, pool.methods.size, layout.methodIdsOff),
            MapEntry(TYPE_CLASS_DEF_ITEM, layout.classCount, layout.classDefsOff),
        )
        if (layout.typeListCount > 0) entries.add(MapEntry(TYPE_TYPE_LIST, layout.typeListCount, layout.typeListStart))
        if (layout.codeCount > 0) entries.add(MapEntry(TYPE_CODE_ITEM, layout.codeCount, layout.codeStart))
        entries.add(MapEntry(TYPE_STRING_DATA_ITEM, pool.strings.size, layout.stringDataStart))
        entries.add(MapEntry(TYPE_CLASS_DATA_ITEM, layout.classCount, layout.classDataStart))
        entries.add(MapEntry(TYPE_MAP_LIST, 1, mapOff))

        data.writeInt(entries.size)
        entries.forEach { entry ->
            data.writeShort(entry.type)
            data.writeShort(0)
            data.writeInt(entry.size)
            data.writeInt(entry.offset)
        }
        return mapOff
    }

    private fun writeHeader(
        buf: ByteBuffer,
        fileSize: Int,
        dataStart: Int,
        mapOff: Int,
        layout: SectionOffsets,
        pool: DexConstantPool,
    ) {
        buf.put(DEX_MAGIC)
        buf.putInt(0) // checksum placeholder
        buf.put(ByteArray(20)) // SHA-1 placeholder
        buf.putInt(fileSize)
        buf.putInt(HEADER_SIZE)
        buf.putInt(ENDIAN_CONSTANT)
        buf.putInt(0) // link_size
        buf.putInt(0) // link_off
        buf.putInt(mapOff)
        buf.putInt(pool.strings.size).putInt(layout.stringIdsOff)
        buf.putInt(pool.types.size).putInt(layout.typeIdsOff)
        buf.putInt(pool.protos.size).putInt(layout.protoIdsOff)
        buf.putInt(pool.fields.size).putInt(layout.fieldIdsOff)
        buf.putInt(pool.methods.size).putInt(layout.methodIdsOff)
        buf.putInt(layout.classCount).putInt(layout.classDefsOff)
        buf.putInt(fileSize - dataStart).putInt(dataStart)
    }

    private fun writeIdTables(
        buf: ByteBuffer,
        specs: List<StubClassSpec>,
        pool: DexConstantPool,
        stringDataOffsets: IntArray,
        protoTypeListOffsets: IntArray,
        classDataOffsets: IntArray,
    ) {
        stringDataOffsets.forEach { buf.putInt(it) }
        pool.types.forEach { desc -> buf.putInt(pool.stringIndex(desc)) }
        pool.protos.forEachIndexed { idx, proto ->
            buf.putInt(pool.stringIndex(proto.shorty))
            buf.putInt(pool.typeIndex(proto.returnDescriptor))
            buf.putInt(protoTypeListOffsets[idx])
        }
        pool.fields.forEach { field ->
            buf.putShort(pool.typeIndex(field.ownerDescriptor).toShort())
            buf.putShort(pool.typeIndex(field.typeDescriptor).toShort())
            buf.putInt(pool.stringIndex(field.name))
        }
        pool.methods.forEach { method ->
            buf.putShort(pool.typeIndex(method.ownerDescriptor).toShort())
            buf.putShort(pool.protoIndex(method.paramDescriptors, method.returnDescriptor).toShort())
            buf.putInt(pool.stringIndex(method.name))
        }
        specs.forEachIndexed { idx, spec ->
            buf.putInt(pool.typeIndex(spec.classDescriptor))
            buf.putInt(ACC_PUBLIC)
            buf.putInt(pool.typeIndex(spec.superDescriptor))
            buf.putInt(0) // interfaces_off
            buf.putInt(NO_INDEX) // source_file_idx
            buf.putInt(0) // annotations_off
            buf.putInt(classDataOffsets[idx])
            buf.putInt(0) // static_values_off
        }
    }

    private fun patchSignatureAndChecksum(bytes: ByteArray) {
        val sha1 = MessageDigest.getInstance("SHA-1").apply {
            update(bytes, 32, bytes.size - 32)
        }.digest()
        System.arraycopy(sha1, 0, bytes, 12, 20)

        val adler = Adler32().apply { update(bytes, 12, bytes.size - 12) }.value.toInt()
        ByteBuffer.wrap(bytes, 8, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(adler)
    }

    private fun align4(value: Int): Int = (value + 3) and -4

    private data class EncodedMethod(val methodIdx: Int, val accessFlags: Int, val code: DexCodeItem)
    private data class CompiledClassMethods(
        val directMethods: List<EncodedMethod>,
        val virtualMethods: List<EncodedMethod>,
    )
    private data class TypeListLayout(val firstOffset: Int, val count: Int, val byProto: IntArray)
    private data class CodeItemLayout(val firstOffset: Int, val count: Int, val offsets: Map<EncodedMethod, Int>)
    private data class StringDataLayout(val firstOffset: Int, val offsets: IntArray)
    private data class ClassDataLayout(val firstOffset: Int, val offsets: IntArray)
    private data class MapEntry(val type: Int, val size: Int, val offset: Int)
    private data class SectionOffsets(
        val stringIdsOff: Int,
        val typeIdsOff: Int,
        val protoIdsOff: Int,
        val fieldIdsOff: Int,
        val methodIdsOff: Int,
        val classDefsOff: Int,
        val classCount: Int,
        val typeListStart: Int,
        val typeListCount: Int,
        val codeStart: Int,
        val codeCount: Int,
        val stringDataStart: Int,
        val classDataStart: Int,
    )

    private class DexDataWriter(private val baseOffset: Int) {
        private val out = ByteArrayOutputStream()

        fun currentOffset(): Int = baseOffset + out.size()

        fun align4() {
            while ((currentOffset() and 3) != 0) out.write(0)
        }

        fun writeByte(value: Int) = out.write(value and 0xFF)

        fun writeBytes(bytes: ByteArray) = out.write(bytes)

        fun writeShort(value: Int) {
            out.write(value and 0xFF)
            out.write((value ushr 8) and 0xFF)
        }

        fun writeInt(value: Int) {
            out.write(value and 0xFF)
            out.write((value ushr 8) and 0xFF)
            out.write((value ushr 16) and 0xFF)
            out.write((value ushr 24) and 0xFF)
        }

        fun writeUleb128(value: Int) {
            var remaining = value
            do {
                var byteVal = remaining and 0x7F
                remaining = remaining ushr 7
                if (remaining != 0) byteVal = byteVal or 0x80
                out.write(byteVal)
            } while (remaining != 0)
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }
}
