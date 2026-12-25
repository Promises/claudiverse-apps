@file:OptIn(ExperimentalObjCName::class)

package dev.claudiverse.approval

import kotlin.experimental.ExperimentalObjCName
import kotlin.native.ObjCName

/**
 * One command a machine asks to run as root. There is no way to make one but
 * [openRequest], so whatever holds a Request holds what the pinned machine
 * signed. Its strings come from a program that may want to deceive: show each
 * through [display] and none in any other way.
 */
@ObjCName(swiftName = "AdminRequest")
public class Request internal constructor(
    /** The request hash: what an answer is about. Of the bytes whose signature was checked. */
    public val hash: String,
    /** The key that signed it. The name to show is the one stored for this key at pairing. */
    public val hostKeyId: String,
    /** What the machine calls itself. */
    public val host: String,
    /** The file that will be executed. It can be another than the first of [argv]. */
    public val exe: String,
    public val argv: List<String>,
    public val cwd: String,
    /** The script that will be run, when there is one; its path is one of [argv]. */
    public val script: Script?,
    /**
     * The arguments known to name something that can be changed after the
     * approval. An empty list is no promise: a path inside a longer string,
     * as in `sh -c "cat /home/x/f"`, is not seen, nor are files that a
     * program reads on its own, or that a service writes for its users. Never show it as "safe"; show [NOT_CHECKED].
     */
    public val changeable: List<Changeable>,
    /** The caller's reason. A claim. */
    public val why: String,
    /** The name the caller gives, or empty. A claim. */
    public val seat: String,
    public val caller: Caller,
    /** The command is stopped after this many seconds. */
    public val timeoutS: Int,
    /** The caller gets only the exit code. */
    public val noOutput: Boolean,
    /** Unix time in seconds, by the machine's clock: only the machine decides what is too late. */
    public val created: Long,
    public val expires: Long,
)

/** To be shown with every request, whether or not arguments are listed as changeable. */
public const val NOT_CHECKED: String =
    "Not checked: files named inside a longer text, files the program opens by itself, " +
        "and files a service fills with users' text, such as logs."

@ObjCName(swiftName = "AdminScript")
public class Script internal constructor(public val path: String, public val text: String)

/** Argument [index] of a request, and the first [path] in it that somebody else can change. */
@ObjCName(swiftName = "AdminChangeable")
public data class Changeable(val index: Int, val path: String)

/** Who asked: [uid] and [pid] from the machine's kernel, [process] a name its owner can choose. */
@ObjCName(swiftName = "AdminCaller")
public data class Caller(val uid: Long, val pid: Long, val process: String)

/** Opens a request. [trusted] gives the key pinned at pairing for a key id, or null. */
public fun openRequest(envelope: ByteArray, trusted: (keyId: String) -> PublicKey?): Opened<Request> =
    openEnvelope(envelope, Domain.Request, trusted, ::readRequest)

internal fun readRequest(payload: ByteArray, keyId: String): Request {
    val f = parseStrictJson(payload).reader(
        setOf(
            "v", "type", "host", "host_key_id", "nonce", "exe", "argv", "cwd", "files", "changeable", "why", "seat",
            "caller", "timeout_s", "no_output", "created", "expires",
        ),
    )
    rule(f.number("v") == VERSION && f.text("type") == "request", "not a version 1 request")
    rule(f.hash("host_key_id") == keyId, "the request names another machine's key")
    f.hash("nonce")

    val argv = f.texts("argv")
    rule(argv.size in 1..256, "not 1 to 256 arguments")
    rule(argv.sumOf(::utf8Size) <= 32_768, "the arguments are too long")
    val exe = f.sized("exe", 1..MAX_PATH)
    val cwd = f.sized("cwd", 1..MAX_PATH)
    rule(exe.startsWith("/") && cwd.startsWith("/"), "the program or the folder is not an absolute path")
    rule((argv + exe + cwd).none { '\u0000' in it }, "a NUL character in the command")

    val files = f.objects("files").map { file ->
        val r = file.reader(setOf("path", "sha256", "text"))
        val text = r.sized("text", 1..32_768)
        rule(r.hash("sha256") == sha256Hex(text.encodeToByteArray()), "the script is not the one that was hashed")
        val path = r.sized("path", 1..MAX_PATH)
        rule(path in argv, "the script is not in the command")
        Script(path, text)
    }
    rule(files.size <= 1, "more than one script")

    val changeable = f.objects("changeable").map { c ->
        val r = c.reader(setOf("index", "path"))
        val index = r.number("index")
        rule(index in 1..argv.lastIndex, "a changeable argument that is not there")
        Changeable(index.toInt(), r.sized("path", 1..MAX_PATH))
    }
    rule(changeable.zipWithNext().all { (a, b) -> a.index < b.index }, "the changeable arguments are not in order")

    val caller = f.fields("caller").reader(setOf("uid", "pid", "process"))
    val uid = caller.number("uid")
    val pid = caller.number("pid")
    rule(uid <= 0xFFFF_FFFFL && pid <= Int.MAX_VALUE, "no such user or process number")
    val timeoutS = f.number("timeout_s")
    rule(timeoutS in 1..600, "the time limit is not 1 to 600 seconds")
    val created = f.number("created")
    val expires = f.number("expires")
    rule(created > 0 && expires - created in 1..600, "not open for 1 to 600 seconds")

    return Request(
        hash = sha256Hex(payload),
        hostKeyId = keyId,
        host = f.sized("host", 0..MAX_NAME),
        exe = exe,
        argv = argv,
        cwd = cwd,
        script = files.singleOrNull(),
        changeable = changeable,
        why = f.sized("why", 1..1_000),
        seat = f.sized("seat", 0..MAX_NAME),
        caller = Caller(uid, pid, caller.sized("process", 0..64)),
        timeoutS = timeoutS.toInt(),
        noOutput = f.bool("no_output"),
        created = created,
        expires = expires,
    )
}

private const val MAX_PATH = 4_096
private const val MAX_NAME = 100

private fun utf8Size(s: String): Int = s.encodeToByteArray().size

/** A text of so many bytes of UTF-8. */
private fun FieldReader.sized(name: String, bytes: IntRange): String =
    text(name).also { rule(utf8Size(it) in bytes, "\"$name\" is not ${bytes.first} to ${bytes.last} bytes") }
