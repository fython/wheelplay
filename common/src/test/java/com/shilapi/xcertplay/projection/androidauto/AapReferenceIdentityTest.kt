package com.shilapi.xcertplay.projection.androidauto

import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AapReferenceIdentityTest {
    @Test fun certificateUsesGoogleReferenceIdentityAndMatchesPrivateKey() {
        val certificate = AapReferenceIdentity.certificate()

        assertTrue(certificate.subjectX500Principal.name.contains("Google-Android-Reference"))
        assertTrue(certificate.issuerX500Principal.name.contains("Google Automotive Link"))
        assertEquals("SHA256withRSA", certificate.sigAlgName)

        val publicKey = certificate.publicKey as RSAPublicKey
        val privateKey = AapReferenceIdentity.privateKey() as RSAPrivateCrtKey
        assertEquals(publicKey.modulus, privateKey.modulus)
        assertEquals(publicKey.publicExponent, privateKey.publicExponent)
    }
}
