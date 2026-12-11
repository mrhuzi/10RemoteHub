package org.remotehub.android.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import javax.crypto.Cipher
import kotlin.concurrent.thread

class LocalAdbActivatorTest {

    @Test
    fun encodeAdbPublicKeyStructMatchesAospBinaryLayout() {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()
        val pub = kp.public as RSAPublicKey

        val struct = LocalAdbActivator.encodeAdbPublicKeyStruct(pub)
        assertEquals(524, struct.size)

        val buf = ByteBuffer.wrap(struct).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, buf.int) // 2048 bits / 32

        val n0inv = buf.int.toLong() and 0xffffffffL
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0 = pub.modulus.mod(r32)
        // AOSP invariant: (n0 * n0inv) mod 2^32 == 2^32 - 1 (-1 mod 2^32)
        val product = n0.multiply(BigInteger.valueOf(n0inv)).mod(r32)
        assertEquals(r32.subtract(BigInteger.ONE), product)

        val modLe = ByteArray(256).also { buf.get(it) }
        val reconstructedMod = BigInteger(1, modLe.reversedArray())
        assertEquals(pub.modulus, reconstructedMod)

        val rrLe = ByteArray(256).also { buf.get(it) }
        val reconstructedRr = BigInteger(1, rrLe.reversedArray())
        assertEquals(BigInteger.ONE.shiftLeft(4096).mod(pub.modulus), reconstructedRr)

        assertEquals(pub.publicExponent.toInt(), buf.int)
    }

    @Test
    fun signAdbTokenMatchesPkcs1Sha1DigestInfoFormat() {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()
        val token = ByteArray(20) { (it + 7).toByte() }

        val sig = LocalAdbActivator.signAdbToken(kp.private, token)
        assertEquals(256, sig.size)

        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.DECRYPT_MODE, kp.public)
        val decrypted = cipher.doFinal(sig)
        assertEquals(35, decrypted.size) // 15-byte SHA-1 DigestInfo prefix + 20-byte token
        assertArrayEquals(token, decrypted.copyOfRange(15, 35))
    }

    @Test
    fun safeAppendAccessibilityCommandPreservesExistingServices() {
        val cmd = LocalAdbActivator.buildSafeAppendAccessibilityShellCommand()
        assertTrue(cmd.contains("settings get secure enabled_accessibility_services"))
        assertTrue(cmd.contains("org.remotehub.android/org.remotehub.android.service.RemoteAccessibilityService"))
        assertTrue(cmd.contains("\"\$PREV:\$SVC\""))
        assertTrue(cmd.contains("settings put secure accessibility_enabled 1"))
        assertTrue(cmd.contains("echo OK_A11Y"))
    }

    @Test
    fun runShellCommandCompletesAuthPubKeyApprovalAndShellRoundTrip() {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()

        val receivedCommands = mutableListOf<String>()
        var sawSignature = false
        var sawPubKey = false

        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val t = thread(isDaemon = true) {
                server.accept().use { sock ->
                    val input = DataInputStream(sock.getInputStream())
                    val output = sock.getOutputStream()

                    val cnxn = LocalAdbActivator.readMessage(input)
                    assertEquals(LocalAdbActivator.A_CNXN, cnxn.command)

                    // Challenge with random 20-byte token
                    val token = ByteArray(20) { (it * 3).toByte() }
                    LocalAdbActivator.writeMessage(output, LocalAdbActivator.A_AUTH, LocalAdbActivator.ADB_AUTH_TOKEN, 0, token)

                    val authSig = LocalAdbActivator.readMessage(input)
                    assertEquals(LocalAdbActivator.A_AUTH, authSig.command)
                    assertEquals(LocalAdbActivator.ADB_AUTH_SIGNATURE, authSig.arg0)
                    sawSignature = true

                    // Simulate unrecognized key -> ask for public key
                    LocalAdbActivator.writeMessage(output, LocalAdbActivator.A_AUTH, LocalAdbActivator.ADB_AUTH_TOKEN, 0, token)

                    val authPub = LocalAdbActivator.readMessage(input)
                    assertEquals(LocalAdbActivator.A_AUTH, authPub.command)
                    assertEquals(LocalAdbActivator.ADB_AUTH_RSAPUBLICKEY, authPub.arg0)
                    val pubText = String(authPub.data, StandardCharsets.UTF_8)
                    assertTrue(pubText.contains("10RemoteHub@local"))
                    sawPubKey = true

                    // User clicked Allow on TV -> send CNXN
                    LocalAdbActivator.writeMessage(
                        output,
                        LocalAdbActivator.A_CNXN,
                        0x01000000,
                        65536,
                        "device::model=TV\u0000".toByteArray(StandardCharsets.UTF_8),
                    )

                    val open = LocalAdbActivator.readMessage(input)
                    assertEquals(LocalAdbActivator.A_OPEN, open.command)
                    val openDest = String(open.data, StandardCharsets.UTF_8).trimEnd('\u0000')
                    receivedCommands.add(openDest)

                    val remoteId = 42
                    LocalAdbActivator.writeMessage(output, LocalAdbActivator.A_OKAY, remoteId, open.arg0, ByteArray(0))
                    LocalAdbActivator.writeMessage(
                        output,
                        LocalAdbActivator.A_WRTE,
                        remoteId,
                        open.arg0,
                        "OK_A11Y\n".toByteArray(StandardCharsets.UTF_8),
                    )
                    val clientOkay = LocalAdbActivator.readMessage(input)
                    assertEquals(LocalAdbActivator.A_OKAY, clientOkay.command)
                    LocalAdbActivator.writeMessage(output, LocalAdbActivator.A_CLSE, remoteId, open.arg0, ByteArray(0))
                }
            }

            val outcome = LocalAdbActivator.runShellCommand(
                host = "127.0.0.1",
                port = server.localPort,
                keyPair = kp,
                shellCommand = LocalAdbActivator.buildSafeAppendAccessibilityShellCommand(),
                connectTimeoutMs = 2_000,
                approvalTimeoutMs = 4_000,
            )
            t.join(3_000)

            assertTrue(outcome.ok)
            assertEquals("OK", outcome.code)
            assertTrue(sawSignature)
            assertTrue(sawPubKey)
            assertEquals(1, receivedCommands.size)
            assertTrue(receivedCommands[0].startsWith("shell:PREV="))
        }
    }

    @Test
    fun runShellCommandReportsCleanErrorWhenPortClosed() {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()
        val closedPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

        val outcome = LocalAdbActivator.runShellCommand(
            host = "127.0.0.1",
            port = closedPort,
            keyPair = kp,
            shellCommand = "echo hi",
            connectTimeoutMs = 1_000,
        )
        assertFalse(outcome.ok)
        assertEquals("CONNECT_REFUSED", outcome.code)
        assertTrue(outcome.message.contains("5555"))
    }
}
