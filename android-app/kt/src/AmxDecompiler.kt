package com.openmp.app

import java.util.Locale

/**
 * AMX → 伪 Pawn 反编译（寄存器风格，带表达式跟踪）。
 *
 * 目标不是还原原作者代码，而是给出可读的等价结构：寄存器运算、调用、分支/标签，
 * 局部/全局变量名尽量取自调试信息，字符串直接内联。复杂控制流退化为 goto。
 */
class AmxDecompiler(private val amx: AmxFile) {

    private val out = StringBuilder(64 * 1024)
    private val fnNames = HashMap<Int, String>()
    private val globalsByName = HashMap<Int, String>()

    // 寄存器表达式跟踪（近似，跨标签处重置）
    private var pri = "pri"
    private var alt = "alt"
    private val pushes = ArrayList<String>()

    fun decompile(): String {
        for (f in amx.publics) fnNames[f.key] = f.value
        for (f in amx.functions()) if (fnNames[f.start] == null) fnNames[f.start] = f.name
        for (g in amx.symbols) {
            if (g.isGlobal && !g.isFunction && g.name.isNotEmpty()) globalsByName[g.address] = g.name
        }

        header()
        globals()
        var count = 0
        for (fn in amx.functions()) {
            if (out.length > MAX_OUTPUT) {
                out.append("\n// 输出过长，已截断\n")
                break
            }
            emitFunction(fn)
            count++
        }
        out.append("\n// 共 ").append(count).append(" 个函数\n")
        return out.toString()
    }

    // ---------- 头部 ----------
    private fun header() {
        out.append("// 由 OMP Android 从 AMX 反编译（伪代码，非原始源码）\n")
        out.append("// 格式：32 位")
        out.append(if (amx.isCompact) "，紧凑编码" else "")
        out.append(if (amx.hasDebug) "，含调试信息" else "，无调试信息")
        out.append("\n// 代码 ").append(amx.codeSize).append(" 字节，数据 ").append(amx.dataSize).append(" 字节\n")
        out.append("// publics: ").append(amx.publics.size)
        out.append("，natives: ").append(amx.natives.size)
        out.append("，符号: ").append(amx.symbols.size).append('\n')
    }

    // ---------- 全局变量 ----------
    private fun globals() {
        val list = amx.symbols.filter {
            it.isGlobal && !it.isFunction && it.name.isNotEmpty() && !it.name.startsWith("__")
        }
        if (list.isEmpty()) return
        out.append("\n// ---------- 全局变量 ----------\n")
        for (g in list.distinctBy { it.name }) {
            out.append("new ").append(identifier(g.name))
            if (g.dims > 0) out.append("[]")
            out.append("; // 0x").append(fmt(g.address)).append('\n')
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
            if (i.op < 0) continue
            val n = amx.opName(i.op)
            if (n.startsWith("j") && i.operands.isNotEmpty()) {
                val t = i.operands[0]
                if (t > 0) set.add(t)
            }
        }
        return set
    }

    // ---------- 函数 ----------
    private fun emitFunction(fn: AmxFunction) {
        val insns = decodeRange(fn.start, fn.end)
        if (insns.isEmpty()) return
        val targets = collectTargets(insns)

        val params = amx.symbols
            .filter { it.isLocal && it.codeStart == fn.start && it.address > 0 && it.name.isNotEmpty() }
            .sortedBy { it.address }
        val locals = amx.symbols
            .filter { it.isLocal && (it.codeStart == fn.start || it.codeStart == 0) && it.address < 0 && it.name.isNotEmpty() }
            .distinctBy { it.name }
            .sortedBy { it.address }

        out.append('\n')
        out.append(if (fn.isPublic) "public " else "")
        out.append(identifier(fnNames[fn.start] ?: fn.name))
        out.append('(')
        out.append(params.joinToString(", ") { p ->
            identifier(p.name) + if (p.dims > 0) "[]" else ""
        })
        out.append(") // 0x").append(fmt(fn.start)).append('\n')
        out.append("{\n")
        for (l in locals) {
            if (l.name.startsWith("__")) continue
            out.append("    new ").append(identifier(l.name))
            if (l.dims > 0) out.append("[]")
            out.append(";\n")
        }
        if (locals.any { !it.name.startsWith("__") }) out.append('\n')

        pri = "pri"; alt = "alt"; pushes.clear()
        var skipAddr = -1
        var lastLine = -1
        var i = 0
        while (i < insns.size) {
            val ins = insns[i]
            if (ins.addr == skipAddr) { i++; continue }
            val addr = ins.addr

            if (addr in targets) {
                out.append("L_").append(fmt(addr)).append(":\n")
                pri = "pri"; alt = "alt"; pushes.clear()
            }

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
                // 调试伪指令 / 无实际语义
                n == "proc" || n == "break" || n == "nop" || n == "halt" ||
                    n == "line" || n == "file" || n == "symbol" || n == "srange" || n == "symtag" ||
                    n == "stack" || n == "bounds" -> {}

                // 加载
                n == "load.pri" -> st("pri", globalExpr(a0)).also { pri = globalExpr(a0) }
                n == "load.alt" -> st("alt", globalExpr(a0)).also { alt = globalExpr(a0) }
                n == "load.both" -> {
                    st("pri", globalExpr(a0)); st("alt", globalExpr(a1))
                    pri = globalExpr(a0); alt = globalExpr(a1)
                }
                n == "load.i" -> { val e = deref(pri); st("pri", e); pri = e }
                n == "lodb.i" -> { val e = deref(bin(pri, "+", alt)); st("pri", e); pri = e }
                n == "const.pri" -> { val e = literal(a0); st("pri", e); pri = e }
                n == "const.alt" -> { val e = literal(a0); st("alt", e); alt = e }
                n == "addr.pri" -> { val e = "&" + globalExpr(a0); st("pri", e); pri = e }
                n == "addr.alt" -> { val e = "&" + globalExpr(a0); st("alt", e); alt = e }
                n == "load.s.pri" -> { val e = localExpr(a0, fn); st("pri", e); pri = e }
                n == "load.s.alt" -> { val e = localExpr(a0, fn); st("alt", e); alt = e }
                n == "load.s.both" -> {
                    pri = localExpr(a0, fn); alt = localExpr(a1, fn)
                    st("pri", pri); st("alt", alt)
                }
                n == "lref.pri" -> { val e = deref(globalExpr(a0)); st("pri", e); pri = e }
                n == "lref.alt" -> { val e = deref(globalExpr(a0)); st("alt", e); alt = e }
                n == "lref.s.pri" -> { val e = deref(localExpr(a0, fn)); st("pri", e); pri = e }
                n == "lref.s.alt" -> { val e = deref(localExpr(a0, fn)); st("alt", e); alt = e }

                // 存储
                n == "stor.pri" -> line("${globalExpr(a0)} = ${pri}")
                n == "stor.alt" -> line("${globalExpr(a0)} = ${alt}")
                n == "stor.s.pri" -> line("${localExpr(a0, fn)} = ${pri}")
                n == "stor.s.alt" -> line("${localExpr(a0, fn)} = ${alt}")
                n == "sref.pri" -> line("*${w(localExpr(a0, fn))} = ${pri}")
                n == "sref.alt" -> line("*${w(localExpr(a0, fn))} = ${alt}")
                n == "stor.i" -> line("*${w(alt)} = ${pri}")
                n == "strb.i" -> line("*(char*)${w(alt)} = ${pri}")

                n == "move.pri" -> { pri = alt; line("pri = $pri") }
                n == "move.alt" -> { alt = pri; line("alt = $alt") }
                n == "xchg" -> {
                    val t = pri; pri = alt; alt = t
                    line("swap(pri, alt)")
                }
                n == "zero.pri" -> { pri = "0"; line("pri = 0") }
                n == "zero.alt" -> { alt = "0"; line("alt = 0") }
                n == "zero" -> line("${globalExpr(a0)} = 0")
                n == "zero.s" -> line("${localExpr(a0, fn)} = 0")

                // 压栈（只在调用处展开，不逐条输出）
                n == "push.pri" -> pushes.add(pri)
                n == "push.alt" -> pushes.add(alt)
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
                n == "pop.pri" -> { pri = pushPop(); line("pri = $pri") }
                n == "pop.alt" -> { alt = pushPop(); line("alt = $alt") }

                // 算术 / 位运算
                n == "add" -> { pri = bin(pri, "+", alt); st("pri", pri) }
                n == "sub" -> { pri = bin(pri, "-", alt); st("pri", pri) }
                n == "sub.alt" -> { pri = bin(alt, "-", pri); st("pri", pri) }
                n == "mul" -> { pri = bin(pri, "*", alt); st("pri", pri) }
                n == "div" -> { pri = bin(pri, "/", alt); st("pri", pri) }
                n == "sdiv" -> { pri = bin(pri, "/", alt) + " /* 有符号 */"; st("pri", pri) }
                n == "sdiv.alt" -> { pri = bin(alt, "/", pri) + " /* 有符号 */"; st("pri", pri) }
                n == "mod" -> { pri = bin(pri, "%", alt); st("pri", pri) }
                n == "smod" -> { pri = bin(pri, "%", alt) + " /* 有符号 */"; st("pri", pri) }
                n == "umul" -> { pri = "umul(${w(pri)}, ${w(alt)})"; st("pri", pri) }
                n == "udiv" -> { pri = "udiv(${w(pri)}, ${w(alt)})"; st("pri", pri) }
                n == "add.c" -> { pri = bin(pri, "+", a0.toString()); st("pri", pri) }
                n == "smul.c" -> { pri = bin(pri, "*", a0.toString()); st("pri", pri) }
                n == "shl.c.pri" -> { pri = bin(pri, "<<", a0.toString()); st("pri", pri) }
                n == "shl" -> { pri = bin(pri, "<<", alt); st("pri", pri) }
                n == "shr" -> { pri = bin(pri, ">>", alt); st("pri", pri) }
                n == "sshr" -> { pri = bin(pri, ">>", alt) + " /* 有符号 */"; st("pri", pri) }
                n == "and" -> { pri = bin(pri, "&", alt); st("pri", pri) }
                n == "or" -> { pri = bin(pri, "|", alt); st("pri", pri) }
                n == "xor" -> { pri = bin(pri, "^", alt); st("pri", pri) }
                n == "not" -> { pri = "!${w(pri)}"; st("pri", pri) }
                n == "neg" -> { pri = "-${w(pri)}"; st("pri", pri) }
                n == "invert" -> { pri = "~${w(pri)}"; st("pri", pri) }
                n == "inc.pri" -> { pri = bin(pri, "+", "1"); st("pri", pri) }
                n == "inc.alt" -> { alt = bin(alt, "+", "1"); st("alt", alt) }
                n == "dec.pri" -> { pri = bin(pri, "-", "1"); st("pri", pri) }
                n == "dec.alt" -> { alt = bin(alt, "-", "1"); st("alt", alt) }
                n == "inc" -> line("${globalExpr(a0)}++")
                n == "dec" -> line("${globalExpr(a0)}--")
                n == "inc.s" -> line("${localExpr(a0, fn)}++")
                n == "dec.s" -> line("${localExpr(a0, fn)}--")
                n == "inc.i" -> line("(*${w(pri)})++")
                n == "dec.i" -> line("(*${w(pri)})--")
                n == "sign.pri" -> { pri = "sign(${w(pri)})"; st("pri", pri) }
                n == "sign.alt" -> { alt = "sign(${w(alt)})"; st("alt", alt) }

                // 数组 / 内存
                n == "lidx" -> { pri = "*" + w(bin(alt, "+", bin(pri, "*", "4"))); st("pri", pri) }
                n == "idxaddr" -> { pri = bin(alt, "+", bin(pri, "*", "4")); st("pri", pri) }
                n == "fill" -> line("fill(${w(alt)}, ${w(pri)}, $a0 /* 字节 */)")
                n == "heap" -> { alt = "hea"; line("alt = hea; hea += $a0") }

                // 比较
                n == "eq" -> { pri = cmp(pri, "==", alt); st("pri", pri) }
                n == "neq" -> { pri = cmp(pri, "!=", alt); st("pri", pri) }
                n == "less" -> { pri = cmp(pri, "<", alt); st("pri", pri) }
                n == "leq" -> { pri = cmp(pri, "<=", alt); st("pri", pri) }
                n == "grtr" -> { pri = cmp(pri, ">", alt); st("pri", pri) }
                n == "geq" -> { pri = cmp(pri, ">=", alt); st("pri", pri) }
                n == "sless" -> { pri = cmp(pri, "<", alt); st("pri", pri) }
                n == "sleq" -> { pri = cmp(pri, "<=", alt); st("pri", pri) }
                n == "sgrtr" -> { pri = cmp(pri, ">", alt); st("pri", pri) }
                n == "sgeq" -> { pri = cmp(pri, ">=", alt); st("pri", pri) }
                n == "eq.c.pri" -> { pri = cmp(pri, "==", a0.toString()); st("pri", pri) }
                n == "eq.c.alt" -> { alt = cmp(alt, "==", a0.toString()); st("alt", alt) }

                // 分支
                n == "jump" -> { line("goto ${label(a0, fn)}"); resetRegs() }
                n == "jzer" -> line("if (${w(pri)} == 0) goto ${label(a0, fn)}")
                n == "jnz" -> line("if (${w(pri)} != 0) goto ${label(a0, fn)}")
                n == "jeq" -> line("if (${w(pri)} == ${w(alt)}) goto ${label(a0, fn)}")
                n == "jneq" -> line("if (${w(pri)} != ${w(alt)}) goto ${label(a0, fn)}")
                n == "jless" -> line("if (${w(pri)} < ${w(alt)}) goto ${label(a0, fn)}")
                n == "jleq" -> line("if (${w(pri)} <= ${w(alt)}) goto ${label(a0, fn)}")
                n == "jgrtr" -> line("if (${w(pri)} > ${w(alt)}) goto ${label(a0, fn)}")
                n == "jgeq" -> line("if (${w(pri)} >= ${w(alt)}) goto ${label(a0, fn)}")
                n == "jsless" -> line("if (${w(pri)} < ${w(alt)}) goto ${label(a0, fn)} // 有符号")
                n == "jsleq" -> line("if (${w(pri)} <= ${w(alt)}) goto ${label(a0, fn)} // 有符号")
                n == "jsgrtr" -> line("if (${w(pri)} > ${w(alt)}) goto ${label(a0, fn)} // 有符号")
                n == "jsgeq" -> line("if (${w(pri)} >= ${w(alt)}) goto ${label(a0, fn)} // 有符号")
                n == "switch" -> line("switch (${w(pri)}) // case 表 @0x${fmt(a0)}")
                n == "casetbl" -> {}
                n == "ret" -> { line("return"); resetRegs() }
                n == "retn" -> { line("return ${pri}"); resetRegs() }
                n == "call" -> { pri = "${fnName(a0)}(...)"; line("pri = $pri") }

                // 原生函数
                n == "sysreq.c" || n == "sysreq.d" -> {
                    val native = amx.natives.getOrElse(a0) { "native_$a0" }
                    var nArgs = -1
                    val next = insns.getOrNull(i + 1)
                    if (next != null && amx.opName(next.op) == "stack") {
                        nArgs = next.operands.getOrElse(0) { 0 } / 4 - 1
                        skipAddr = next.addr
                    }
                    pri = emitCall(native, nArgs)
                }
                n == "sysreq.n" || n == "sysreq.nd" -> {
                    val native = amx.natives.getOrElse(a0) { "native_$a0" }
                    pri = emitCall(native, a1)
                }

                n == "swap.pri" -> {
                    val t = if (pushes.isNotEmpty()) pushes.removeAt(pushes.size - 1) else "pop()"
                    pushes.add(pri)
                    pri = t
                    line("pri = swap(stack) -> $pri")
                }
                n == "swap.alt" -> {
                    val t = if (pushes.isNotEmpty()) pushes.removeAt(pushes.size - 1) else "pop()"
                    pushes.add(alt)
                    alt = t
                    line("alt = swap(stack) -> $alt")
                }

                else -> line("// $n${operandText(ins)}")
            }
            i++
        }
        if (pushes.isNotEmpty()) line("// 未消费的压栈: " + pushes.joinToString(", "))
        out.append("}\n")
    }

    private fun emitCall(native: String, nArgs: Int): String {
        val args = if (nArgs in 0..pushes.size) pushes.takeLast(nArgs).reversed() else emptyList()
        val call = identifier(native) + "(" + args.joinToString(", ") + ")"
        line(call)
        if (args.isNotEmpty()) repeat(nArgs) { if (pushes.isNotEmpty()) pushes.removeAt(pushes.size - 1) }
        if (nArgs < 0) line("// 参数个数未知")
        return call
    }

    private fun st(reg: String, value: String) = line("$reg = $value")

    private fun line(s: String) {
        out.append("    ").append(s).append('\n')
    }

    // ---------- 名称/字面量 ----------
    private fun fnName(addr: Int): String = identifier(fnNames[addr] ?: "sub_" + fmt(addr))

    private fun label(target: Int, fn: AmxFunction): String {
        if (target < fn.start || target >= fn.end) return "0x" + fmt(target) + " /* 函数外 */"
        return "L_" + fmt(target)
    }

    private fun resetRegs() {
        pri = "pri"; alt = "alt"; pushes.clear()
    }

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
        globalsByName[v]?.let { return identifier(it) }
        return v.toString()
    }

    private fun deref(addr: String): String = "*" + w(addr)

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

    private fun pushPop(): String =
        if (pushes.isNotEmpty()) pushes.removeAt(pushes.size - 1) else "pop()"

    private fun fmt(v: Int): String = String.format(Locale.US, "%04X", v)

    private fun baseName(path: String): String =
        path.substringAfterLast('/').substringAfterLast('\\').ifEmpty { path }

    private fun operandText(ins: AmxInsn): String =
        if (ins.operands.isEmpty()) "" else " " + ins.operands.joinToString(", ")

    /** 原子表达式：数字、名字、字符串、a[i] 这类不需要括号 */
    private fun isAtom(s: String): Boolean {
        if (s.isEmpty()) return false
        if (s.startsWith("\"")) return true
        if (s.startsWith("-") && s.length > 1 && s.drop(1).all { it.isDigit() }) return true
        return s.all { it.isLetterOrDigit() || it == '_' || it == '@' || it == '.' || it == '[' || it == ']' }
    }

    private fun w(s: String): String = if (isAtom(s)) s else "($s)"

    private fun bin(a: String, op: String, b: String): String = "${w(a)} $op ${w(b)}"
    private fun cmp(a: String, op: String, b: String): String = "(${w(a)} $op ${w(b)})"

    companion object {
        private const val MAX_OUTPUT = 600_000
    }
}
