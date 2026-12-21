package com.modlab.sandbox.engine.binder.loopback

/**
 * Emitted Dalvik bytecode payload for a single DEX `code_item`.
 */
internal data class DexCodeItem(val registersSize: Int, val insSize: Int, val outsSize: Int, val insns: ShortArray)

/**
 * Constant-pool index lookup provided by [DexBytecodeWriter] while encoding instructions.
 */
internal interface DexIndexLookup {
    fun typeIndex(descriptor: String): Int

    fun fieldIndex(ownerDescriptor: String, name: String, typeDescriptor: String): Int

    fun methodIndex(
        ownerDescriptor: String,
        name: String,
        paramDescriptors: List<String>,
        returnDescriptor: String,
    ): Int
}

/**
 * Primitive boxing/unboxing descriptor metadata used by [DexMethodCodeEmitter].
 */
internal data class PrimitiveBoxInfo(
    val primitiveDesc: String,
    val boxDescriptor: String,
    val unboxMethodName: String,
    val isWide: Boolean,
)

/**
 * Emits minimal, verifier-safe Dalvik bytecode (DEX 035) for generated `IXxx$Stub` subclasses.
 *
 * Uses 5 low local scratch registers (`v0..v4`) so `this` is always at `v5` (`< 16`) and all
 * `invoke-*` / `iget-object` / `new-array` operands remain within 4-bit register bounds even when
 * an AIDL method declares 20+ parameters.
 */
internal object DexMethodCodeEmitter {
    private const val LOCAL_SCRATCH_REGS = 5
    private const val REG_ARGS_ARRAY = 0
    private const val REG_BRIDGE = 1
    private const val REG_INDEX = 2
    private const val REG_TMP = 3
    private const val REG_THIS = 5

    private const val OP_MOVE_FROM16 = 0x02
    private const val OP_MOVE_WIDE_FROM16 = 0x05
    private const val OP_MOVE_OBJECT_FROM16 = 0x08
    private const val OP_MOVE_RESULT = 0x0a
    private const val OP_MOVE_RESULT_WIDE = 0x0b
    private const val OP_MOVE_RESULT_OBJECT = 0x0c
    private const val OP_RETURN_VOID = 0x0e
    private const val OP_RETURN = 0x0f
    private const val OP_RETURN_WIDE = 0x10
    private const val OP_RETURN_OBJECT = 0x11
    private const val OP_CONST_4 = 0x12
    private const val OP_CONST_16 = 0x13
    private const val OP_CHECK_CAST = 0x1f
    private const val OP_NEW_ARRAY = 0x23
    private const val OP_APUT_OBJECT = 0x4d
    private const val OP_IGET_OBJECT = 0x54
    private const val OP_INVOKE_VIRTUAL = 0x6e
    private const val OP_INVOKE_DIRECT = 0x70
    private const val OP_INVOKE_STATIC = 0x71
    private const val OP_INVOKE_INTERFACE = 0x72

    private const val OBJECT_DESCRIPTOR = "Ljava/lang/Object;"
    private const val OBJECT_ARRAY_DESCRIPTOR = "[Ljava/lang/Object;"

    val PRIMITIVE_BOXES: Map<String, PrimitiveBoxInfo> = mapOf(
        "Z" to PrimitiveBoxInfo("Z", "Ljava/lang/Boolean;", "booleanValue", isWide = false),
        "B" to PrimitiveBoxInfo("B", "Ljava/lang/Byte;", "byteValue", isWide = false),
        "C" to PrimitiveBoxInfo("C", "Ljava/lang/Character;", "charValue", isWide = false),
        "S" to PrimitiveBoxInfo("S", "Ljava/lang/Short;", "shortValue", isWide = false),
        "I" to PrimitiveBoxInfo("I", "Ljava/lang/Integer;", "intValue", isWide = false),
        "J" to PrimitiveBoxInfo("J", "Ljava/lang/Long;", "longValue", isWide = true),
        "F" to PrimitiveBoxInfo("F", "Ljava/lang/Float;", "floatValue", isWide = false),
        "D" to PrimitiveBoxInfo("D", "Ljava/lang/Double;", "doubleValue", isWide = true),
    )

    fun emitConstructor(superInitMethodIdx: Int, passNullArg: Boolean): DexCodeItem {
        val code = InsnBuffer()
        if (passNullArg) {
            code.emitConst4(reg = 0, value = 0)
            code.emitInvoke35c(OP_INVOKE_DIRECT, superInitMethodIdx, intArrayOf(1, 0))
            code.emitOp(OP_RETURN_VOID)
            return DexCodeItem(registersSize = 2, insSize = 1, outsSize = 2, insns = code.toShortArray())
        }
        code.emitInvoke35c(OP_INVOKE_DIRECT, superInitMethodIdx, intArrayOf(0))
        code.emitOp(OP_RETURN_VOID)
        return DexCodeItem(registersSize = 1, insSize = 1, outsSize = 1, insns = code.toShortArray())
    }

    fun emitNoOpVoid(): DexCodeItem = DexCodeItem(
        registersSize = 1,
        insSize = 1,
        outsSize = 0,
        insns = shortArrayOf(OP_RETURN_VOID.toShort()),
    )

    fun emitForwardingMethod(
        methodIndex: Int,
        spec: StubMethodSpec,
        ownerDescriptor: String,
        bridgeFieldName: String,
        lookup: DexIndexLookup,
    ): DexCodeItem {
        val code = InsnBuffer()
        val paramSlots = spec.paramDescriptors.sumOf { if (isWide(it)) 2 else 1 }
        val insSize = 1 + paramSlots
        val totalRegs = LOCAL_SCRATCH_REGS + insSize

        emitPackArguments(code, spec.paramDescriptors, lookup)

        val bridgeFieldIdx = lookup.fieldIndex(
            ownerDescriptor = ownerDescriptor,
            name = bridgeFieldName,
            typeDescriptor = StubClassSpec.BRIDGE_TYPE_DESCRIPTOR,
        )
        val dispatchIdx = lookup.methodIndex(
            ownerDescriptor = StubClassSpec.BRIDGE_TYPE_DESCRIPTOR,
            name = "dispatch",
            paramDescriptors = listOf("I", OBJECT_ARRAY_DESCRIPTOR),
            returnDescriptor = OBJECT_DESCRIPTOR,
        )
        code.emitIgetObject(destReg = REG_BRIDGE, objReg = REG_THIS, fieldIdx = bridgeFieldIdx)
        code.emitConst16(reg = REG_INDEX, value = methodIndex)
        code.emitInvoke35c(OP_INVOKE_INTERFACE, dispatchIdx, intArrayOf(REG_BRIDGE, REG_INDEX, REG_ARGS_ARRAY))

        emitReturnSequence(code, spec.returnDescriptor, lookup)
        return DexCodeItem(
            registersSize = totalRegs,
            insSize = insSize,
            outsSize = 3,
            insns = code.toShortArray(),
        )
    }

    private fun emitPackArguments(code: InsnBuffer, paramDescriptors: List<String>, lookup: DexIndexLookup) {
        if (paramDescriptors.isEmpty()) {
            code.emitConst4(reg = REG_ARGS_ARRAY, value = 0)
            return
        }
        code.emitConst16(reg = REG_ARGS_ARRAY, value = paramDescriptors.size)
        val objArrayType = lookup.typeIndex(OBJECT_ARRAY_DESCRIPTOR)
        code.emitNewArray(destReg = REG_ARGS_ARRAY, sizeReg = REG_ARGS_ARRAY, typeIdx = objArrayType)

        var paramReg = REG_THIS + 1
        for (i in paramDescriptors.indices) {
            val desc = paramDescriptors[i]
            code.emitConst16(reg = REG_INDEX, value = i)
            val box = PRIMITIVE_BOXES[desc]
            if (box == null) {
                emitStoreRefParam(code, paramReg)
                paramReg += 1
            } else {
                emitBoxAndStoreParam(code, paramReg, box, lookup)
                paramReg += if (box.isWide) 2 else 1
            }
        }
    }

    private fun emitStoreRefParam(code: InsnBuffer, paramReg: Int) {
        if (paramReg <= 0xFF) {
            code.emitAputObject(srcReg = paramReg, arrReg = REG_ARGS_ARRAY, idxReg = REG_INDEX)
        } else {
            code.emitMoveFrom16(OP_MOVE_OBJECT_FROM16, destReg = REG_TMP, srcReg = paramReg)
            code.emitAputObject(srcReg = REG_TMP, arrReg = REG_ARGS_ARRAY, idxReg = REG_INDEX)
        }
    }

    private fun emitBoxAndStoreParam(code: InsnBuffer, paramReg: Int, box: PrimitiveBoxInfo, lookup: DexIndexLookup) {
        val valueOfIdx = lookup.methodIndex(
            ownerDescriptor = box.boxDescriptor,
            name = "valueOf",
            paramDescriptors = listOf(box.primitiveDesc),
            returnDescriptor = box.boxDescriptor,
        )
        if (box.isWide) {
            code.emitMoveFrom16(OP_MOVE_WIDE_FROM16, destReg = REG_TMP, srcReg = paramReg)
            code.emitInvoke35c(OP_INVOKE_STATIC, valueOfIdx, intArrayOf(REG_TMP, REG_TMP + 1))
        } else {
            code.emitMoveFrom16(OP_MOVE_FROM16, destReg = REG_TMP, srcReg = paramReg)
            code.emitInvoke35c(OP_INVOKE_STATIC, valueOfIdx, intArrayOf(REG_TMP))
        }
        code.emitSingleReg(OP_MOVE_RESULT_OBJECT, REG_TMP)
        code.emitAputObject(srcReg = REG_TMP, arrReg = REG_ARGS_ARRAY, idxReg = REG_INDEX)
    }

    private fun emitReturnSequence(code: InsnBuffer, returnDesc: String, lookup: DexIndexLookup) {
        if (returnDesc == "V") {
            code.emitOp(OP_RETURN_VOID)
            return
        }
        code.emitSingleReg(OP_MOVE_RESULT_OBJECT, REG_TMP)
        val box = PRIMITIVE_BOXES[returnDesc]
        if (box == null) {
            if (returnDesc != OBJECT_DESCRIPTOR) {
                code.emitCheckCast(reg = REG_TMP, typeIdx = lookup.typeIndex(returnDesc))
            }
            code.emitSingleReg(OP_RETURN_OBJECT, REG_TMP)
            return
        }
        code.emitCheckCast(reg = REG_TMP, typeIdx = lookup.typeIndex(box.boxDescriptor))
        val unboxIdx = lookup.methodIndex(
            ownerDescriptor = box.boxDescriptor,
            name = box.unboxMethodName,
            paramDescriptors = emptyList(),
            returnDescriptor = box.primitiveDesc,
        )
        code.emitInvoke35c(OP_INVOKE_VIRTUAL, unboxIdx, intArrayOf(REG_TMP))
        if (box.isWide) {
            code.emitSingleReg(OP_MOVE_RESULT_WIDE, REG_TMP)
            code.emitSingleReg(OP_RETURN_WIDE, REG_TMP)
        } else {
            code.emitSingleReg(OP_MOVE_RESULT, REG_TMP)
            code.emitSingleReg(OP_RETURN, REG_TMP)
        }
    }

    private fun isWide(descriptor: String): Boolean = descriptor == "J" || descriptor == "D"

    private class InsnBuffer {
        private var units = ShortArray(32)
        private var size = 0

        fun emitOp(opcode: Int) = append(opcode and 0xFF)

        fun emitSingleReg(opcode: Int, reg: Int) = append((opcode and 0xFF) or ((reg and 0xFF) shl 8))

        fun emitConst4(reg: Int, value: Int) = append((OP_CONST_4) or ((reg and 0xF) shl 8) or ((value and 0xF) shl 12))

        fun emitConst16(reg: Int, value: Int) {
            append(OP_CONST_16 or ((reg and 0xFF) shl 8))
            append(value and 0xFFFF)
        }

        fun emitMoveFrom16(opcode: Int, destReg: Int, srcReg: Int) {
            append((opcode and 0xFF) or ((destReg and 0xFF) shl 8))
            append(srcReg and 0xFFFF)
        }

        fun emitCheckCast(reg: Int, typeIdx: Int) {
            append(OP_CHECK_CAST or ((reg and 0xFF) shl 8))
            append(typeIdx and 0xFFFF)
        }

        fun emitNewArray(destReg: Int, sizeReg: Int, typeIdx: Int) {
            append(OP_NEW_ARRAY or ((destReg and 0xF) shl 8) or ((sizeReg and 0xF) shl 12))
            append(typeIdx and 0xFFFF)
        }

        fun emitAputObject(srcReg: Int, arrReg: Int, idxReg: Int) {
            append(OP_APUT_OBJECT or ((srcReg and 0xFF) shl 8))
            append((arrReg and 0xFF) or ((idxReg and 0xFF) shl 8))
        }

        fun emitIgetObject(destReg: Int, objReg: Int, fieldIdx: Int) {
            append(OP_IGET_OBJECT or ((destReg and 0xF) shl 8) or ((objReg and 0xF) shl 12))
            append(fieldIdx and 0xFFFF)
        }

        fun emitInvoke35c(opcode: Int, methodIdx: Int, regs: IntArray) {
            val count = regs.size
            val g = if (count > 4) regs[4] and 0xF else 0
            val c = if (count > 0) regs[0] and 0xF else 0
            val d = if (count > 1) regs[1] and 0xF else 0
            val e = if (count > 2) regs[2] and 0xF else 0
            val f = if (count > 3) regs[3] and 0xF else 0
            append((opcode and 0xFF) or (g shl 8) or ((count and 0xF) shl 12))
            append(methodIdx and 0xFFFF)
            append(c or (d shl 4) or (e shl 8) or (f shl 12))
        }

        fun toShortArray(): ShortArray = units.copyOf(size)

        private fun append(unit: Int) {
            if (size == units.size) {
                units = units.copyOf(units.size * 2)
            }
            units[size++] = unit.toShort()
        }
    }
}
