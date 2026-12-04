package com.openmp.app

import java.util.Locale

/**
 * AMX → 伪 Pawn 反编译（寄存器风格）。
 *
 * 目标不是还原原作者代码，而是给出可读的等价结构：寄存器运算、调用、分支/标签、
 * 局部/全局变量名尽量取自调试信息，字符串直接内联。复杂控制流退化为 goto。
 */
class AmxDecompiler(private val amx: AmxFile) {

    private val out = StringBuilder(64 * 1024)
    private val fnNames = HashMap<Int, String>()
    private val globalsByName = HashMap<Int, String>()

    private val hex get() = "%04X"

    fun decompile(): String {
        for (f in amx.publics) fnNames[f.key] = f.value
        for (f in amx.functions()) if (fnNames[f.start] == null) fnNames[f.start] = f.name
        for (g in amx.symbols) if (g.isGlobal && !g.isFunction && g.name.isNotEmpty()) globalsByName[g.address] = g.name

        header()
        globals()
        var count = 0
        for (fn in amx.functions()) {
            if (out.length > MAX_OUTPUT) { out.append("\n// 输出过长，已截断\n"); break }
            emitFunction(fn); count++
        }
        out.append("\n// 共 $count 个函数\n")
        return out.toString()
    }

    // ---------- 头部 ----------
    private fun header() {
        out.append("// 由 OMP Android 从 AMX 反编译（伪代码，非原始源码）\n")
        out.append("// 格式: 32 位")
        out.append(if (amx.isCompact) "，紧凑编码" else "")
        out.append(if (amx.hasDebug) "，含调试信息" else "，无调试信息")
        out.append("\n// 代码 ${amx.codeSize} 字节，数据 ${amx.dataSize} 字节\n")
        out.append("// publics: ${amx.publics.size}，natives: ${amx.natives.size}，符号: ${amx.symbols.size}\n")
    }

    // ---------- 全局变量 ----------
    private fun globals() {
        val list = amx.symbols.filter { it.isGlobal && !it.isFunction && it.name.isNotEmpty() }
        if (list.isEmpty()) return
        out.append("\n// ---------- 全局变量 ----------\n")
        for (g in list.distinctBy { it.name }) {
            out.append("new ${identifier(g.name)}; // 0x").append(fmt(g.address)).append('\n')
        }
    }

    // ---------- 指令解码 ----------
    private fun decodeRange(start: Int, end: Int): List<AmxInsn> {
        val res = ArrayList<AmxInsn>()
        var addr = start
        val limit = end.coerceAtMost(amx.codeSize)
        while (addr < limit) {
            val ins = amx.decode(addr) ?: break
            res.add(ins)
            val len = 4 + ins.operands.size * 4
            addr += if (len > 0) len else 4
            if (res.size > 200000) break
        }
        return res
    }

    private fun collectTargets(insns: List<AmxInsn>): HashSet<Int> {
        val set = HashSet<Int>()
        for (i in insns) {
            val n = amx.opName(i.op)
            val isJump = i.op >= 0 && (n.startsWith("j") || n == "call" || n == "switch")
            if (isJump && i.operands.isNotEmpty()) {
                val t = jumpTarget(i)
                if (t > 0) set.add(t)
            }
        }
        return set
    }

    private fun jumpTarget(ins: AmxInsn): Int = ins.operands.firstOrNull() ?: -1

    // ---------- 函数 ----------
    private fun emitFunction(fn: AmxFunction) {
        val insns = decodeRange(fn.start, fn.end)
        if (insns.isEmpty()) return
        val targets = collectTargets(insns)
        val name = identifier(fnNames[fn.start] ?: fn.name)
        out.append('\n')
        out.append(if (fn.isPublic) "public $name()" else "$name()")
        out.append(" // 0x").append(fmt(fn.start)).append('\n')
        out.append("{\n")

        val pushes = ArrayList<String>()
        var skipAddr = -1
        var lastLine = -1
        var i = 0
        while (i < insns.size) {
            val ins = insns[i]
            if (ins.addr == skipAddr) { i++; continue }
            val addr = ins.addr
            if (addr in targets) out.append("L_").append(fmt(addr)).append(":\n")

            val line = amx.lineFor(addr)
            if (line != null && line.line != lastLine) {
                lastLine = line.line
                out.append("    // ").append(baseName(line.file)).append(':').append(line.line).append('\n')
            }

            if (ins.op < 0) {
                out.append("    // 非法指令 @0x").append(fmt(addr)).append('\n')
                i++; continue
            }
            val n = amx.opName(ins.op)
            val a0 = ins.operands.getOrElse(0) { 0 }
            val a1 = ins.operands.getOrElse(1) { 0 }

            when {
                n == "proc" || n == "halt" || n == "break" || n == "nop" -> out.append("    // $n\n")

                n == "load.pri" -> out.append("    pri = ").append(globalExpr(a0)).append('\n')
                n == "load.alt" -> out.append("    alt = ").append(globalExpr(a0)).append('\n')
                n == "load.both" -> out.append("    pri = ").append(globalExpr(a0)).append("; alt = ").append(globalExpr(a1)).append('\n')
                n == "load.i" -> out.append("    pri = *pri\n")
                n == "lodb.i" -> out.append("    pri = *(pri + alt)\n")
                n == "const.pri" -> out.append("    pri = ").append(literal(a0)).append('\n')
                n == "const.alt" -> out.append("    alt = ").append(literal(a0)).append('\n')
                n == "addr.pri" -> out.append("    pri = &").append(globalExpr(a0)).append('\n')
                n == "addr.alt" -> out.append("    alt = &").append(globalExpr(a0)).append('\n')
                n == "load.s.pri" -> out.append("    pri = ").append(localExpr(a0, fn)).append('\n')
                n == "load.s.alt" -> out.append("    alt = ").append(localExpr(a0, fn)).append('\n')
                n == "load.s.both" -> out.append("    pri = ").append(localExpr(a0, fn)).append("; alt = ").append(localExpr(a1, fn)).append('\n')
                n == "lref.pri" -> out.append("    pri = *").append(globalExpr(a0)).append('\n')
                n == "lref.alt" -> out.append("    alt = *").append(globalExpr(a0)).append('\n')
                n == "lref.s.pri" -> out.append("    pri = *").append(localExpr(a0, fn)).append('\n')
                n == "lref.s.alt" -> out.append("    alt = *").append(localExpr(a0, fn)).append('\n')

                n == "stor.pri" -> out.append("    ").append(globalExpr(a0)).append(" = pri\n")
                n == "stor.alt" -> out.append("    ").append(globalExpr(a0)).append(" = alt\n")
                n == "stor.s.pri" -> out.append("    ").append(localExpr(a0, fn)).append(" = pri\n")
                n == "stor.s.alt" -> out.append("    ").append(localExpr(a0, fn)).append(" = alt\n")
                n == "sref.pri" -> out.append("    *").append(localExpr(a0, fn)).append(" = pri\n")
                n == "sref.alt" -> out.append("    *").append(localExpr(a0, fn)).append(" = alt\n")
                n == "stor.i" -> out.append("    *pri = alt\n")
                n == "strb.i" -> out.append("    *(char*)pri = alt\n")

                n == "move.pri" -> out.append("    pri = alt\n")
                n == "move.alt" -> out.append("    alt = pri\n")
                n == "xchg" -> out.append("    swap(pri, alt)\n")
                n == "zero.pri" -> out.append("    pri = 0\n")
                n == "zero.alt" -> out.append("    alt = 0\n")
                n == "zero" -> out.append("    ").append(globalExpr(a0)).append(" = 0\n")
                n == "zero.s" -> out.append("    ").append(localExpr(a0, fn)).append(" = 0\n")

                n == "push.pri" -> pushes.add("pri")
                n == "push.alt" -> pushes.add("alt")
                n == "push.c" -> pushes.add(literal(a0))
                n == "push" -> pushes.add(globalExpr(a0))
                n == "push.s" -> pushes.add(localExpr(a0, fn))
                n == "push.adr" -> pushes.add("&" + localExpr(a0, fn))
                n == "push.r" -> pushes.add("ret")
                n == "push2.c" -> { pushes.add(literal(a0)); pushes.add(literal(a1)) }
                n == "push2.adr" -> { pushes.add("&" + localExpr(a0, fn)); pushes.add("&" + localExpr(a1, fn)) }
                n == "push3.c" -> for (v in ins.operands) pushes.add(literal(v))
                n == "push4.c" -> for (v in ins.operands) pushes.add(literal(v))
                n == "push5.c" -> for (v in ins.operands) pushes.add(literal(v))
                n == "pop.pri" -> out.append("    pri = pop()\n")
                n == "pop.alt" -> out.append("    alt = pop()\n")
                n == "stack" -> out.append("    // stack $a0\n")

                n == "add" -> out.append("    pri += alt\n")
                n == "sub" -> out.append("    pri -= alt\n")
                n == "sub.alt" -> out.append("    pri = alt - pri\n")
                n == "mul" -> out.append("    pri *= alt\n")
                n == "div" -> out.append("    pri /= alt\n")
                n == "sdiv" -> out.append("    pri /= alt; // 有符号余数在 alt\n")
                n == "sdiv.alt" -> out.append("    pri = alt / pri\n")
                n == "mod" -> out.append("    pri %= alt\n")
                n == "smod" -> out.append("    pri %= alt; // 有符号\n")
                n == "umul" -> out.append("    pri = umul(pri, alt)\n")
                n == "udiv" -> out.append("    pri = udiv(pri, alt)\n")
                n == "add.c" -> out.append("    pri += ").append(a0).append('\n')
                n == "smul.c" -> out.append("    pri *= ").append(a0).append('\n')
                n == "inc.pri" -> out.append("    pri++\n")
                n == "inc.alt" -> out.append("    alt++\n")
                n == "dec.pri" -> out.append("    pri--\n")
                n == "dec.alt" -> out.append("    alt--\n")
                n == "inc" -> out.append("    ").append(globalExpr(a0)).append("++\n")
                n == "dec" -> out.append("    ").append(globalExpr(a0)).append("--\n")
                n == "inc.s" -> out.append("    ").append(localExpr(a0, fn)).append("++\n")
                n == "dec.s" -> out.append("    ").append(localExpr(a0, fn)).append("--\n")
                n == "not" -> out.append("    pri = !pri\n")
                n == "neg" -> out.append("    pri = -pri\n")
                n == "invert" -> out.append("    pri = ~pri\n")
                n == "sign.pri" -> out.append("    pri = sign(pri)\n")
                n == "sign.alt" -> out.append("    alt = sign(alt)\n")

                n == "eq" -> out.append("    pri = (pri == alt)\n")
                n == "neq" -> out.append("    pri = (pri != alt)\n")
                n == "less" -> out.append("    pri = (pri < alt)\n")
                n == "leq" -> out.append("    pri = (pri <= alt)\n")
                n == "grtr" -> out.append("    pri = (pri > alt)\n")
                n == "geq" -> out.append("    pri = (pri >= alt)\n")
                n == "sless" -> out.append("    pri = (pri < alt) // 有符号\n")
                n == "sleq" -> out.append("    pri = (pri <= alt) // 有符号\n")
                n == "sgrtr" -> out.append("    pri = (pri > alt) // 有符号\n")
                n == "sgeq" -> out.append("    pri = (pri >= alt) // 有符号\n")
                n == "eq.c.pri" -> out.append("    pri = (pri == ").append(a0).append(")\n")
                n == "eq.c.alt" -> out.append("    alt = (alt == ").append(a0).append(")\n")
                n == "zero.pri" -> out.append("    pri = 0\n")

                n == "call" -> out.append("    call ").append(fnName(a0)).append('\n')
                n == "jump" -> out.append("    goto L_").append(fmt(a0)).append('\n')
                n == "jzer" -> out.append("    if (pri == 0) goto L_").append(fmt(a0)).append('\n')
                n == "jnz" -> out.append("    if (pri != 0) goto L_").append(fmt(a0)).append('\n')
                n == "jeq" -> out.append("    if (pri == alt) goto L_").append(fmt(a0)).append('\n')
                n == "jneq" -> out.append("    if (pri != alt) goto L_").append(fmt(a0)).append('\n')
                n == "jless" -> out.append("    if (pri < alt) goto L_").append(fmt(a0)).append('\n')
                n == "jleq" -> out.append("    if (pri <= alt) goto L_").append(fmt(a0)).append('\n')
                n == "jgrtr" -> out.append("    if (pri > alt) goto L_").append(fmt(a0)).append('\n')
                n == "jgeq" -> out.append("    if (pri >= alt) goto L_").append(fmt(a0)).append('\n')
                n == "jsless" -> out.append("    if (pri < alt) goto L_").append(fmt(a0)).append(" // 有符号\n")
                n == "jsleq" -> out.append("    if (pri <= alt) goto L_").append(fmt(a0)).append(" // 有符号\n")
                n == "jsgrtr" -> out.append("    if (pri > alt) goto L_").append(fmt(a0)).append(" // 有符号\n")
                n == "jsgeq" -> out.append("    if (pri >= alt) goto L_").append(fmt(a0)).append(" // 有符号\n")
                n == "switch" -> out.append("    switch (pri) // 表 @0x").append(fmt(a0)).append('\n')
                n == "casetbl" -> out.append("    // case 表 $a0 项\n")
                n == "ret" -> out.append("    return\n")
                n == "retn" -> out.append("    return pri\n")

                n == "sysreq.c" || n == "sysreq.d" -> {
                    val native = amx.natives.getOrElse(a0) { "native_$a0" }
                    var nArgs = -1
                    val next = insns.getOrNull(i + 1)
                    if (next != null && amx.opName(next.op) == "stack") {
                        nArgs = next.operands.getOrElse(0) { 0 } / 4 - 1
                        skipAddr = next.addr
                    }
                    val args = if (nArgs in 0..pushes.size) pushes.takeLast(nArgs).reversed() else emptyList()
                    out.append("    ").append(identifier(native)).append('(').append(args.joinToString(", ")).append(")\n")
                    if (args.isNotEmpty()) repeat(nArgs) { if (pushes.isNotEmpty()) pushes.removeAt(pushes.size - 1) }
                    if (nArgs < 0) out.append("    // 参数个数未知\n")
                }
                n == "sysreq.n" || n == "sysreq.nd" -> {
                    val native = amx.natives.getOrElse(a0) { "native_$a0" }
                    val nArgs = a1
                    val args = if (nArgs in 0..pushes.size) pushes.takeLast(nArgs).reversed() else emptyList()
                    out.append("    ").append(identifier(native)).append('(').append(args.joinToString(", ")).append(")\n")
                    if (args.isNotEmpty()) repeat(nArgs) { if (pushes.isNotEmpty()) pushes.removeAt(pushes.size - 1) }
                }

                n == "bounds" -> out.append("    // bounds $a0\n")
                n == "heap" -> out.append("    heap $a0\n")
                n == "swap.pri" -> out.append("    pri = swap16(pri)\n")
                n == "swap.alt" -> out.append("    alt = swap16(alt)\n")
                n == "file" || n == "symbol" || n == "line" || n == "srange" || n == "symtag" ->
                    out.append("    // $n（调试伪指令）\n")

                else -> out.append("    ").append(n).append(operandText(ins)).append('\n')
            }
            i++
        }
        if (pushes.isNotEmpty()) out.append("    // 未消费的压栈: ").append(pushes.joinToString(", ")).append('\n')
        out.append("}\n")
    }

    // ---------- 名称/字面量 ----------
    private fun fnName(addr: Int): String = identifier(fnNames[addr] ?: "sub_" + fmt(addr))

    private fun identifier(name: String): String {
        val sb = StringBuilder()
        for ((i, c) in name.withIndex()) {
            val ok = c == '_' || c == '@' || c.isLetterOrDigit()
            sb.append(if (ok && (i > 0 || !c.isDigit())) c else '_')
        }
        val s = sb.toString().ifEmpty { "v" }
        return if (s.first().isDigit()) "_$s" else s
    }

    private fun escape(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "")

    private fun literal(v: Int): String {
        amx.strings[v]?.let { return "\"${escape(it)}\"" }
        return v.toString()
    }

    private fun globalExpr(off: Int): String {
        globalsByName[off]?.let { return identifier(it) }
        return "data_${fmt(off)}"
    }

    private fun localExpr(off: Int, fn: AmxFunction): String {
        val hit = amx.symbols.firstOrNull {
            it.isLocal && it.address == off && (it.codeStart == fn.start || it.codeStart == 0)
        }
        if (hit != null && hit.name.isNotEmpty()) return identifier(hit.name)
        return if (off < 0) "local_m${-off}" else "local_$off"
    }

    private fun operandText(ins: AmxInsn): String =
        if (ins.operands.isEmpty()) "" else " " + ins.operands.joinToString(", ")

    private fun baseName(path: String): String =
        path.substringAfterLast('/').substringAfterLast('\\').ifEmpty { path }

    private fun fmt(v: Int): String = String.format(Locale.US, "%04X", v)

    companion object {
        private const val MAX_OUTPUT = 600_000
    }
}
