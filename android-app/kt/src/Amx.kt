package com.openmp.app

import java.io.File

/** AMX 解析失败（格式不支持/文件损坏）。 */
class AmxFmtException(message: String) : Exception(message)

data class AmxFunction(val name: String, val start: Int, val end: Int, val isPublic: Boolean)

data class AmxSymbol(
    val name: String,
    val address: Int,
    val tag: Int,
    val codeStart: Int,
    val codeEnd: Int,
    val ident: Int,
    val vclass: Int,
    val dims: Int
) {
    val isFunction get() = ident == 9
    val isGlobal get() = vclass == 0
    // Pawn 调试信息里：0=global、1=local（含参数）、2=static
    val isLocal get() = vclass == 1
    val isStatic get() = vclass == 2
}

data class AmxLine(val addr: Int, val line: Int, val file: String)

data class AmxInsn(val addr: Int, val op: Int, val operands: IntArray)

/**
 * 只读 AMX 容器解析：头部、紧凑编码展开、public/native 表、调试信息、字符串与指令。
 * 解析全部防御性处理：调试信息损坏时仍可反编译代码段。
 */
class AmxFile private constructor(val bytes: ByteArray) {

    var headerSize = 0; private set
    var flags = 0; private set
    var defSize = 8; private set
    var cod = 0; private set
    var dat = 0; private set
    var hea = 0; private set
    var stp = 0; private set
    var nametable = 0; private set
    var isCompact = false; private set

    var codeCells: IntArray = IntArray(0); private set
    var dataCells: IntArray = IntArray(0); private set

    val publics = LinkedHashMap<Int, String>()
    val natives = ArrayList<String>()
    val pubvars = LinkedHashMap<Int, String>()
    val symbols = ArrayList<AmxSymbol>()
    val lines = ArrayList<AmxLine>()
    val fileTable = ArrayList<String>()
    val strings = HashMap<Int, String>()

    val hasDebug get() = (flags and 0x02) != 0
    val codeSize get() = dat - cod
    val dataSize get() = hea - dat

    init {
        parseHeader()
        parseCells()
        parseTables()
        scanStrings()
        parseDebug()
    }

    companion object {
        fun parse(file: File): AmxFile = AmxFile(file.readBytes())
    }

    // ---------- 基础读取 ----------
    private fun need(off: Int, len: Int) {
        if (off < 0 || len < 0 || off + len > bytes.size) throw AmxFmtException("读取越界：$off+$len > ${bytes.size}")
    }

    private fun u8(off: Int): Int { need(off, 1); return bytes[off].toInt() and 0xFF }
    private fun i8(off: Int): Int { need(off, 1); return bytes[off].toInt() }
    private fun u16(off: Int): Int { need(off, 2); return (bytes[off].toInt() and 0xFF) or ((bytes[off + 1].toInt() and 0xFF) shl 8) }
    private fun i32(off: Int): Int {
        need(off, 4)
        return (bytes[off].toInt() and 0xFF) or
            ((bytes[off + 1].toInt() and 0xFF) shl 8) or
            ((bytes[off + 2].toInt() and 0xFF) shl 16) or
            ((bytes[off + 3].toInt() and 0xFF) shl 24)
    }

    private fun cstr(off: Int, limit: Int = 4096): String {
        if (off < 0 || off >= bytes.size) return ""
        val sb = StringBuilder()
        var p = off
        while (p < bytes.size && sb.length < limit) {
            val c = bytes[p].toInt() and 0xFF
            if (c == 0) break
            sb.append(c.toChar())
            p++
        }
        return sb.toString()
    }

    private fun parseHeader() {
        need(0, 56)
        if (u16(4) != 0xF1E0) throw AmxFmtException("不是 32 位 AMX（magic=0x${Integer.toHexString(u16(4))}）")
        headerSize = i32(0)
        flags = u16(8)
        defSize = u16(10).let { if (it < 8) 8 else it }
        cod = i32(12); dat = i32(16); hea = i32(20); stp = i32(24)
        nametable = i32(52)
        isCompact = (flags and 0x04) != 0
        if (cod < 56 || dat <= cod || hea < dat || dat > bytes.size) {
            throw AmxFmtException("AMX 段布局异常 (cod=$cod dat=$dat hea=$hea size=${bytes.size})")
        }
        // 紧凑格式的 hea 是展开后的内存大小，可以大于文件本身
        if (!isCompact && hea > bytes.size) {
            throw AmxFmtException("AMX 段布局异常 (cod=$cod dat=$dat hea=$hea size=${bytes.size})")
        }
    }

    private fun parseCells() {
        val codeBytes = dat - cod
        val dataBytes = hea - dat
        if (codeBytes % 4 != 0 || dataBytes % 4 != 0) throw AmxFmtException("段大小不是 4 的倍数")
        codeCells = IntArray(codeBytes / 4)
        dataCells = IntArray(dataBytes / 4)
        val total = codeCells.size + dataCells.size
        if (total <= 0 || total > 32_000_000) throw AmxFmtException("段大小异常（$total 个 cell）")
        if (isCompact) {
            val all = IntArray(total)
            var p = cod
            for (i in 0 until total) {
                var value = 0
                var first = -1
                var count = 0
                var c: Int
                do {
                    if (p >= bytes.size) throw AmxFmtException("紧凑编码截断")
                    c = bytes[p].toInt() and 0xFF
                    if (first < 0) first = c
                    // 高位组在前：value = value*128 + (c & 0x7f)
                    value = (value shl 7) or (c and 0x7F)
                    count++
                    p++
                } while ((c and 0x80) != 0 && count < 5)
                val bits = 7 * count
                if (first >= 0 && (first and 0x40) != 0 && bits < 32) value = value or (-1 shl bits)
                all[i] = value
            }
            System.arraycopy(all, 0, codeCells, 0, codeCells.size)
            System.arraycopy(all, codeCells.size, dataCells, 0, dataCells.size)
        } else {
            for (i in codeCells.indices) codeCells[i] = i32(cod + i * 4)
            for (i in dataCells.indices) dataCells[i] = i32(dat + i * 4)
        }
    }

    private fun entryName(tableOfs: Int, index: Int): String {
        val base = tableOfs + index * defSize
        if (defSize == 8) {
            // 表项布局：address(4) + nameofs(4)，nameofs 是相对文件起始的绝对偏移
            val nameOfs = i32(base + 4)
            if (nameOfs in 0 until bytes.size) return cstr(nameOfs)
            return ""
        }
        return cstr(base + 4)
    }

    private fun parseTables() {
        val pub = i32(32); val nat = i32(36); val lib = i32(40)
        val pv = i32(44); val tags = i32(48)
        if (pub > 0 && nat >= pub) {
            val n = (nat - pub) / defSize
            for (i in 0 until n) {
                val ofs = pub + i * defSize
                if (ofs + defSize > bytes.size) break
                val name = entryName(pub, i)
                val addr = i32(ofs)
                if (name.isNotEmpty()) publics[addr] = name
            }
        }
        if (nat > 0 && lib >= nat) {
            val n = (lib - nat) / defSize
            for (i in 0 until n) {
                if (nat + i * defSize + defSize > bytes.size) break
                natives.add(entryName(nat, i))
            }
        }
        if (pv > 0 && tags >= pv) {
            val n = (tags - pv) / defSize
            for (i in 0 until n) {
                val ofs = pv + i * defSize
                if (ofs + defSize > bytes.size) break
                val name = entryName(pv, i)
                if (name.isNotEmpty()) pubvars[i32(ofs)] = name
            }
        }
    }

    private fun scanStrings() {
        var i = 0
        while (i < dataCells.size) {
            val cell = dataCells[i]
            val c = cell and 0xFF
            if (cell ushr 8 == 0 && c in 32..126) {
                val start = i
                val sb = StringBuilder()
                while (i < dataCells.size && sb.length < 200) {
                    val v = dataCells[i]
                    val ch = v and 0xFF
                    if (v ushr 8 != 0 || ch !in 32..126) break
                    sb.append(ch.toChar()); i++
                }
                val terminated = i < dataCells.size && dataCells[i] == 0
                if (terminated && sb.length >= 3) strings[start * 4] = sb.toString()
            } else {
                i++
            }
        }
    }

    private fun parseDebug() {
        if (!hasDebug) return
        val dbg = headerSize
        if (dbg <= 0 || dbg + 22 > bytes.size) return
        if (u16(dbg + 4) != 0xF1EF) return
        var pos = dbg + 22
        try {
            val fileCount = u16(dbg + 10)
            val addrs = ArrayList<Int>()
            for (i in 0 until fileCount) {
                if (pos + 5 > bytes.size) return
                addrs.add(i32(pos))
                val name = cstr(pos + 4)
                fileTable.add(name)
                pos += 4 + name.length + 1
            }
            fileAddrs = addrs.toIntArray()
            var declared = u16(dbg + 12)
            var lastAddr = -1
            var guard = 0
            while (declared > 0) {
                if (pos + 8 > bytes.size) break
                val a = i32(pos); val ln = i32(pos + 4)
                val fi = fileTable.indices.lastOrNull { fileAddr(it) <= a } ?: 0
                lines.add(AmxLine(a, ln, fileTable.getOrElse(fi) { "" }))
                lastAddr = a; pos += 8; declared--; guard++
                if (guard > 700000) break
            }
            if (declared == 0) {
                while (pos + 8 <= bytes.size) {
                    val a = i32(pos)
                    if (a <= lastAddr) break
                    val ln = i32(pos + 4)
                    val fi = fileTable.indices.lastOrNull { fileAddr(it) <= a } ?: 0
                    lines.add(AmxLine(a, ln, fileTable.getOrElse(fi) { "" }))
                    lastAddr = a; pos += 8
                }
            }
            val symbolCount = u16(dbg + 14)
            for (i in 0 until symbolCount) {
                if (pos + 19 > bytes.size) break
                val address = i32(pos)
                val tag = u16(pos + 4)
                val cs = i32(pos + 6)
                val ce = i32(pos + 10)
                val ident = u8(pos + 14)
                val vclass = u8(pos + 15)
                val dim = u16(pos + 16)
                val name = cstr(pos + 18)
                var p = pos + 18 + name.length + 1 + dim * 6
                if (p <= pos) p = pos + 19
                symbols.add(AmxSymbol(name, address, tag, cs, ce, ident, vclass, dim))
                pos = p
            }
        } catch (e: Exception) {
            // 调试信息损坏：保留已解析部分
        }
    }

    private var fileAddrs: IntArray = IntArray(0)
    private fun fileAddr(i: Int): Int = fileAddrs.getOrElse(i) { 0 }

    fun functions(): List<AmxFunction> {
        val res = ArrayList<AmxFunction>()
        val debugFns = symbols.filter { it.isFunction && it.codeEnd > it.codeStart }
        if (debugFns.isNotEmpty()) {
            // 去掉“容器符号”（范围完整包含另一个函数，如 @timer 覆盖整个文件）
            val kept = debugFns.filter { s ->
                debugFns.none { o ->
                    o !== s && o.codeStart <= s.codeStart && o.codeEnd >= s.codeEnd &&
                        (o.codeStart < s.codeStart || o.codeEnd > s.codeEnd)
                }
            }.distinctBy { it.codeStart to it.codeEnd }
            for (s in kept.sortedBy { it.codeStart }) {
                val end = s.codeEnd.coerceIn(0, codeSize)
                val start = s.codeStart.coerceIn(0, codeSize)
                if (end <= start) continue
                res.add(AmxFunction(s.name, start, end, publics.containsKey(s.address)))
            }
            if (res.isNotEmpty()) return res
        }
        val starts = publics.keys.sorted()
        for ((idx, a) in starts.withIndex()) {
            val end = if (idx + 1 < starts.size) starts[idx + 1] else codeSize
            if (a in 0 until codeSize) {
                res.add(AmxFunction(publics[a] ?: "sub_${a.toString(16)}", a, end, true))
            }
        }
        return res
    }

    fun codeCell(addr: Int): Int {
        val i = addr ushr 2
        return if (i in codeCells.indices) codeCells[i] else 0
    }

    fun dataCell(addr: Int): Int {
        val i = addr ushr 2
        return if (i in dataCells.indices) dataCells[i] else 0
    }

    fun dataString(addr: Int): String? = strings[addr]

    /** 解码一条指令；返回 null 表示地址非法。 */
    fun decode(addr: Int): AmxInsn? {
        if (addr < 0 || addr + 4 > codeSize) return null
        val op = codeCell(addr)
        if (op < 0 || op >= AmxOpcodes.names.size) return AmxInsn(addr, -1, IntArray(0))
        var n = AmxOpcodes.args[op]
        if (n == -1) { // FILE / SYMBOL：1 个长度 + 长度字节
            val len = codeCell(addr + 4)
            n = 1 + ((len + 3) / 4)
        } else if (n == -2) { // CASETBL：num 后跟 2*num+1
            val num = codeCell(addr + 4)
            n = 1 + (2 * num + 1)
        } else if (n < 0) {
            n = 0
        }
        val operands = IntArray(n)
        for (i in 0 until n) {
            val a = addr + 4 + i * 4
            operands[i] = if (a < codeSize) codeCell(a) else 0
        }
        return AmxInsn(addr, op, operands)
    }

    fun opName(op: Int): String = AmxOpcodes.names.getOrElse(op) { "op_$op" }

    fun lineFor(addr: Int): AmxLine? {
        if (lines.isEmpty()) return null
        var lo = 0; var hi = lines.size - 1; var best = -1
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if (lines[mid].addr <= addr) { best = mid; lo = mid + 1 } else hi = mid - 1
        }
        return if (best >= 0) lines[best] else null
    }
}
