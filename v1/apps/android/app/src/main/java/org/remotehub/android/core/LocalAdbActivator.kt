package org.remotehub.android.core

import android.content.Context
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.OutputStream
import java.math.BigInteger
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * Pure-Kotlin standard Android ADB TCP client (RFC/AOSP wire protocol: CNXN / AUTH / OPEN / WRTE / CLSE).
 *
 * Allows a user on a domestic Android TV that stripped `ACTION_ACCESSIBILITY_SETTINGS` (e.g., TCL /
 * Hisense / Skyworth) to enable 10RemoteHub's Accessibility Service in one tap from the LAN web
 * console (even from an iPhone, zero terminal commands) once Network ADB (port 5555) is enabled on
 * the TV. Always goes through Android's official "Allow USB debugging?" RSA approval dialog when
 * `ro.adb.secure=1` and appends safely without overwriting existing OEM accessibility services.
 */
object LocalAdbActivator {
    private const val TAG = "LocalAdbActivator"

    internal const val A_CNXN = 0x4e584e43
    internal const val A_AUTH = 0x48545541
    internal const val A_OPEN = 0x4e45504f
    internal const val A_OKAY = 0x59414b4f
    internal const val A_CLSE = 0x45534c43
    internal const val A_WRTE = 0x45545257

    internal const val ADB_AUTH_TOKEN = 1
    internal const val ADB_AUTH_SIGNATURE = 2
    internal const val ADB_AUTH_RSAPUBLICKEY = 3

    private const val ADB_VERSION = 0x01000000
    private const val ADB_MAX_DATA = 65536
    private const val CONNECT_TIMEOUT_MS = 2_000
    private const val HANDSHAKE_TIMEOUT_MS = 4_000
    private const val USER_APPROVAL_TIMEOUT_MS = 25_000
    private const val SHELL_TIMEOUT_MS = 8_000

    private const val KEY_DIR = "adb_local_key"
    private const val PRIV_FILE = "id_rsa.pkcs8"
    private const val PUB_FILE = "id_rsa.x509"

    private val SHA1_ASN1_PREFIX = byteArrayOf(
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
        0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
    )

    data class ActivationOutcome(
        val ok: Boolean,
        val code: String,
        val message: String,
        val output: String = "",
    )

    internal data class AdbMessage(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val data: ByteArray,
    )

    fun buildSafeAppendAccessibilityShellCommand(): String {
        val svc = "org.remotehub.android/org.remotehub.android.service.RemoteAccessibilityService"
        return "PREV=\$(settings get secure enabled_accessibility_services); " +
            "SVC=\"$svc\"; " +
            "case \":\$PREV:\" in *\":\$SVC:\"*) NEW=\"\$PREV\" ;; *) " +
            "if [ -z \"\$PREV\" ] || [ \"\$PREV\" = \"null\" ]; then NEW=\"\$SVC\"; else NEW=\"\$PREV:\$SVC\"; fi; " +
            "settings put secure enabled_accessibility_services \"\$NEW\" ;; esac; " +
            "settings put secure accessibility_enabled 1; " +
            "echo OK_A11Y"
    }

    /**
     * Attempts to connect to the TV/device's own Network ADB daemon (`127.0.0.1:5555`, with optional
     * fallback to [fallbackLanHost]:5555) and safely append 10RemoteHub to
     * `enabled_accessibility_services`.
     */
    fun enableAccessibilityViaLocalAdb(
        context: Context,
        fallbackLanHost: String? = null,
        port: Int = 5555,
    ): ActivationOutcome {
        val keyPair = runCatching { loadOrCreateKeyPair(context.applicationContext.filesDir) }
            .getOrElse { err ->
                Log.w(TAG, "Failed to prepare RSA keypair: ${err.message}")
                return ActivationOutcome(
                    ok = false,
                    code = "KEY_ERROR",
                    message = "生成本机 ADB 认证密钥失败：${err.message ?: "未知错误"}",
                )
            }
        val hosts = buildList {
            add("127.0.0.1")
            val lan = fallbackLanHost?.trim().orEmpty()
            if (lan.isNotEmpty() && lan != "127.0.0.1" && lan != "0.0.0.0") {
                add(lan)
            }
        }
        var lastOutcome: ActivationOutcome? = null
        for (host in hosts) {
            val res = runShellCommand(
                host = host,
                port = port,
                keyPair = keyPair,
                shellCommand = buildSafeAppendAccessibilityShellCommand(),
            )
            if (res.ok) {
                return res.copy(
                    message = "已通过本机 ADB 安全开启无障碍服务（已保留电视原有系统服务）！",
                )
            }
            lastOutcome = res
            // If we connected and only failed on auth/timeout, don't retry another interface.
            if (res.code != "CONNECT_REFUSED") {
                return res
            }
        }
        return lastOutcome ?: ActivationOutcome(
            ok = false,
            code = "CONNECT_REFUSED",
            message = "未检测到本机 5555 网络调试端口：请先在电视设置中打开「ADB 调试」，或使用下方电脑一键命令。",
        )
    }

    internal fun runShellCommand(
        host: String,
        port: Int,
        keyPair: KeyPair,
        shellCommand: String,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        approvalTimeoutMs: Int = USER_APPROVAL_TIMEOUT_MS,
    ): ActivationOutcome {
        val socket = Socket()
        var sentPubKey = false
        try {
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            val input = DataInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            // 1. Send CNXN
            writeMessage(
                output,
                A_CNXN,
                ADB_VERSION,
                ADB_MAX_DATA,
                "host::10RemoteHub\u0000".toByteArray(StandardCharsets.UTF_8),
            )

            // 2. Handshake / AUTH loop
            var connected = false
            var triedSignature = false
            for (step in 0 until 8) {
                val msg = readMessage(input)
                when (msg.command) {
                    A_CNXN -> {
                        connected = true
                        break
                    }
                    A_AUTH -> {
                        if (msg.arg0 != ADB_AUTH_TOKEN) {
                            return ActivationOutcome(
                                ok = false,
                                code = "AUTH_PROTOCOL",
                                message = "ADB 认证协议返回异常类型（${msg.arg0}），请改用下方电脑命令开启。",
                            )
                        }
                        if (!triedSignature) {
                            triedSignature = true
                            val sig = signAdbToken(keyPair.private, msg.data)
                            writeMessage(output, A_AUTH, ADB_AUTH_SIGNATURE, 0, sig)
                        } else if (!sentPubKey) {
                            sentPubKey = true
                            val pubBytes = encodeAdbPublicKey(
                                keyPair.public as RSAPublicKey,
                                "10RemoteHub@local",
                            )
                            socket.soTimeout = approvalTimeoutMs
                            writeMessage(output, A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, pubBytes)
                        } else {
                            return ActivationOutcome(
                                ok = false,
                                code = "AUTH_REJECTED",
                                message = "电视拒绝了本机 ADB 调试授权，请在电视弹窗中点「允许」后重试。",
                            )
                        }
                    }
                    else -> {
                        // Ignore stray packets during handshake
                    }
                }
            }
            if (!connected) {
                return ActivationOutcome(
                    ok = false,
                    code = "AUTH_FAILED",
                    message = "本机 ADB 握手未完成，请留意电视是否弹出授权框并点击「允许」。",
                )
            }

            // 3. OPEN shell:<cmd>
            socket.soTimeout = SHELL_TIMEOUT_MS
            val localId = 1
            var remoteId = 0
            val openPayload = "shell:$shellCommand\u0000".toByteArray(StandardCharsets.UTF_8)
            writeMessage(output, A_OPEN, localId, 0, openPayload)

            val stdout = ByteArrayOutputStream()
            var opened = false
            for (step in 0 until 128) {
                val msg = try {
                    readMessage(input)
                } catch (_: EOFException) {
                    break
                }
                when (msg.command) {
                    A_OKAY -> {
                        if (msg.arg1 == localId) {
                            remoteId = msg.arg0
                            opened = true
                        }
                    }
                    A_WRTE -> {
                        if (msg.arg1 == localId) {
                            if (remoteId == 0) remoteId = msg.arg0
                            opened = true
                            stdout.write(msg.data)
                            writeMessage(output, A_OKAY, localId, remoteId, ByteArray(0))
                        }
                    }
                    A_CLSE -> {
                        if (msg.arg1 == localId) {
                            if (remoteId == 0) remoteId = msg.arg0
                            runCatching { writeMessage(output, A_CLSE, localId, remoteId, ByteArray(0)) }
                            break
                        }
                    }
                }
            }
            val text = stdout.toString(StandardCharsets.UTF_8.name()).trim()
            if (!opened && text.isEmpty()) {
                return ActivationOutcome(
                    ok = false,
                    code = "SHELL_REJECTED",
                    message = "本机 ADB 已连接，但系统拒绝执行开启命令，请改用下方电脑命令开启。",
                )
            }
            val succeeded = text.contains("OK_A11Y") || text.isEmpty()
            return ActivationOutcome(
                ok = succeeded,
                code = if (succeeded) "OK" else "SHELL_ERROR",
                message = if (succeeded) {
                    "命令已执行成功。"
                } else {
                    "命令执行返回异常：$text"
                },
                output = text,
            )
        } catch (_: ConnectException) {
            return ActivationOutcome(
                ok = false,
                code = "CONNECT_REFUSED",
                message = "未检测到本机 5555 网络调试端口：请先在电视设置里打开「ADB 调试 / 网络调试」（见下方各品牌 3 步指南），再点此按钮；或改用下方电脑命令开启。",
            )
        } catch (_: SocketTimeoutException) {
            return ActivationOutcome(
                ok = false,
                code = if (sentPubKey) "APPROVAL_TIMEOUT" else "TIMEOUT",
                message = if (sentPubKey) {
                    "等待电视授权超时：请看电视大屏是否弹出了「允许调试吗？」，用遥控器勾选「一律允许」并点「允许」，然后重新点一次本按钮即可。"
                } else {
                    "连接本机 ADB 超时，请确认电视已打开网络 ADB 调试，或改用下方电脑命令。"
                },
            )
        } catch (e: SecurityException) {
            return ActivationOutcome(
                ok = false,
                code = "SELINUX_BLOCKED",
                message = "当前系统安全策略禁止 App 访问本机 5555 端口，请改用下方「电脑一键命令」开启（${e.message.orEmpty()}）。",
            )
        } catch (e: Exception) {
            val detail = e.message.orEmpty()
            val blocked = detail.contains("EACCES", ignoreCase = true) ||
                detail.contains("Permission denied", ignoreCase = true)
            return ActivationOutcome(
                ok = false,
                code = if (blocked) "SELINUX_BLOCKED" else "IO_ERROR",
                message = if (blocked) {
                    "当前电视系统限制了本机 App 直连 5555 端口，请改用下方「电脑一键命令」开启。"
                } else {
                    "本机 ADB 开启失败：${detail.ifBlank { e.javaClass.simpleName }}"
                },
            )
        } finally {
            runCatching { socket.close() }
        }
    }

    internal fun loadOrCreateKeyPair(baseDir: File): KeyPair {
        val dir = File(baseDir, KEY_DIR)
        val privFile = File(dir, PRIV_FILE)
        val pubFile = File(dir, PUB_FILE)
        if (privFile.exists() && pubFile.exists()) {
            val loaded = runCatching {
                val kf = KeyFactory.getInstance("RSA")
                val priv = kf.generatePrivate(PKCS8EncodedKeySpec(privFile.readBytes()))
                val pub = kf.generatePublic(X509EncodedKeySpec(pubFile.readBytes()))
                KeyPair(pub, priv)
            }.getOrNull()
            if (loaded != null) return loaded
        }
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()
        dir.mkdirs()
        privFile.writeBytes(kp.private.encoded)
        pubFile.writeBytes(kp.public.encoded)
        runCatching {
            privFile.setReadable(false, false)
            privFile.setReadable(true, true)
            privFile.setWritable(false, false)
            privFile.setWritable(true, true)
        }
        return kp
    }

    /**
     * Signs the raw 20-byte random token sent by `adbd` using RSA PKCS#1 v1.5 with the SHA-1
     * ASN.1 DigestInfo prefix (matching AOSP `RSA_verify(NID_sha1, token, 20, ...)`).
     */
    internal fun signAdbToken(privateKey: java.security.PrivateKey, token: ByteArray): ByteArray {
        val payload = ByteArray(SHA1_ASN1_PREFIX.size + token.size)
        System.arraycopy(SHA1_ASN1_PREFIX, 0, payload, 0, SHA1_ASN1_PREFIX.size)
        System.arraycopy(token, 0, payload, SHA1_ASN1_PREFIX.size, token.size)
        val sig = Signature.getInstance("NONEwithRSA")
        sig.initSign(privateKey)
        sig.update(payload)
        return sig.sign()
    }

    /**
     * Encodes a 2048-bit [RSAPublicKey] into AOSP's 524-byte `RSAPublicKey` binary struct,
     * Base64-encoded with identifier suffix and trailing NUL byte for `A_AUTH(ADB_AUTH_RSAPUBLICKEY)`.
     */
    internal fun encodeAdbPublicKey(publicKey: RSAPublicKey, identifier: String): ByteArray {
        val rawStruct = encodeAdbPublicKeyStruct(publicKey)
        val text = "${base64Encode(rawStruct)} $identifier\u0000"
        return text.toByteArray(StandardCharsets.UTF_8)
    }

    internal fun encodeAdbPublicKeyStruct(publicKey: RSAPublicKey): ByteArray {
        val modSizeBytes = 256
        val modSizeWords = modSizeBytes / 4 // 64
        val modulus = publicKey.modulus
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0 = modulus.mod(r32)
        val n0inv = r32.subtract(n0.modInverse(r32)).mod(r32)
        val rr = BigInteger.ONE.shiftLeft(modSizeBytes * 8 * 2).mod(modulus)

        val buf = ByteBuffer.allocate(4 + 4 + modSizeBytes + modSizeBytes + 4)
            .order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(modSizeWords)
        buf.putInt(n0inv.toInt())
        buf.put(toLittleEndianFixedBytes(modulus, modSizeBytes))
        buf.put(toLittleEndianFixedBytes(rr, modSizeBytes))
        buf.putInt(publicKey.publicExponent.toInt())
        return buf.array()
    }

    private fun toLittleEndianFixedBytes(value: BigInteger, size: Int): ByteArray {
        val raw = value.toByteArray()
        val bigEndian = ByteArray(size)
        val srcOffset = if (raw.size > size) raw.size - size else 0
        val copyLen = minOf(raw.size, size)
        System.arraycopy(raw, srcOffset, bigEndian, size - copyLen, copyLen)
        val le = ByteArray(size)
        for (i in 0 until size) {
            le[i] = bigEndian[size - 1 - i]
        }
        return le
    }

    internal fun checksum(data: ByteArray): Int {
        var sum = 0
        for (b in data) {
            sum += (b.toInt() and 0xff)
        }
        return sum
    }

    internal fun writeMessage(
        output: OutputStream,
        command: Int,
        arg0: Int,
        arg1: Int,
        data: ByteArray,
    ) {
        val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command)
            .putInt(arg0)
            .putInt(arg1)
            .putInt(data.size)
            .putInt(checksum(data))
            .putInt(command xor -1)
            .array()
        output.write(header)
        if (data.isNotEmpty()) {
            output.write(data)
        }
        output.flush()
    }

    internal fun readMessage(input: DataInputStream): AdbMessage {
        val headerBytes = ByteArray(24)
        input.readFully(headerBytes)
        val header = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
        val command = header.int
        val arg0 = header.int
        val arg1 = header.int
        val dataLen = header.int
        header.int // data_check
        val magic = header.int
        if (magic != (command xor -1)) {
            throw IllegalStateException("Invalid ADB header magic")
        }
        if (dataLen < 0 || dataLen > 4 * 1024 * 1024) {
            throw IllegalStateException("Invalid ADB payload size: $dataLen")
        }
        val data = ByteArray(dataLen)
        if (dataLen > 0) {
            input.readFully(data)
        }
        return AdbMessage(command, arg0, arg1, data)
    }

    private const val B64_TABLE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    internal fun base64Encode(input: ByteArray): String {
        val out = StringBuilder(((input.size + 2) / 3) * 4)
        var i = 0
        while (i < input.size) {
            val b0 = input[i++].toInt() and 0xff
            val has1 = i < input.size
            val b1 = if (has1) input[i++].toInt() and 0xff else 0
            val has2 = i < input.size
            val b2 = if (has2) input[i++].toInt() and 0xff else 0
            out.append(B64_TABLE[(b0 ushr 2) and 0x3f])
            out.append(B64_TABLE[((b0 and 0x03) shl 4) or ((b1 ushr 4) and 0x0f)])
            out.append(if (has1) B64_TABLE[((b1 and 0x0f) shl 2) or ((b2 ushr 6) and 0x03)] else '=')
            out.append(if (has2) B64_TABLE[b2 and 0x3f] else '=')
        }
        return out.toString()
    }
}
