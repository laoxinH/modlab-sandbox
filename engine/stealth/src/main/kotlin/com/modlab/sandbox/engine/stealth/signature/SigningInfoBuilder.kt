package com.modlab.sandbox.engine.stealth.signature

import android.annotation.SuppressLint
import android.content.pm.Signature
import android.content.pm.SigningInfo
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.core.model.PackageSignatureSnapshot
import java.io.ByteArrayInputStream
import java.security.PublicKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64

/**
 * Reconstructs Android [Signature] arrays and Android 15–17 [SigningInfo] instances from a
 * pure-JVM [PackageSignatureSnapshot].
 *
 * Uses [HiddenApiReflector] to instantiate internal `android.content.pm.SigningDetails` when
 * available on device, with a graceful `null` fallback in pure-JVM unit test environments.
 */
class SigningInfoBuilder(private val reflector: HiddenApiReflector = HiddenApiReflector()) {
    fun buildSignatures(snapshot: PackageSignatureSnapshot): AppResult<Array<Signature>> = runCatchingResult(
        errorMapper = { cause ->
            EngineError.Package(
                packageName = snapshot.packageName,
                code = CODE_BUILD_SIGNATURES_FAILED,
                message = "Failed to construct Android Signature[] for ${snapshot.packageName}: ${cause.message}",
                cause = cause,
            )
        },
    ) {
        decodeSigners(snapshot.signerCertsBase64).map(::Signature).toTypedArray()
    }

    fun buildSigningInfo(snapshot: PackageSignatureSnapshot): AppResult<SigningInfo?> {
        val currentSigners = resolveCurrentSignatures(snapshot)
        if (currentSigners.isEmpty()) {
            return AppResult.Success(null)
        }
        val pastSigners = buildOptionalPastSignatures(snapshot)
        val signingInfo = tryBuildFromSigningDetails(currentSigners, pastSigners)
            ?: tryBuildViaPublicApi35Ctor(snapshot, currentSigners, pastSigners)
        return AppResult.Success(signingInfo)
    }

    private fun resolveCurrentSignatures(snapshot: PackageSignatureSnapshot): Array<Signature> {
        if (snapshot.signerCertsBase64.isEmpty()) return emptyArray()
        return (buildSignatures(snapshot) as? AppResult.Success)?.data ?: emptyArray()
    }

    private fun buildOptionalPastSignatures(snapshot: PackageSignatureSnapshot): Array<Signature>? {
        if (snapshot.pastSignerCertsBase64.isEmpty()) return null
        val decoded = decodeSigners(snapshot.pastSignerCertsBase64)
        if (decoded.isEmpty()) return null
        val result = runCatchingResult { decoded.map(::Signature).toTypedArray() }
        return (result as? AppResult.Success)?.data
    }

    private fun tryBuildFromSigningDetails(
        currentSigners: Array<Signature>,
        pastSigners: Array<Signature>?,
    ): SigningInfo? {
        val detailsClass = (reflector.findClass(SIGNING_DETAILS_CLASS) as? AppResult.Success)?.data
        val details = detailsClass?.let { instantiateSigningDetails(it, currentSigners, pastSigners) }
        val infoCtor = if (detailsClass != null && details != null) {
            (reflector.findConstructor(SigningInfo::class.java, detailsClass) as? AppResult.Success)?.data
        } else {
            null
        }
        return infoCtor?.let { ctor ->
            (runCatchingResult { ctor.newInstance(details) as? SigningInfo } as? AppResult.Success)?.data
        }
    }

    private fun instantiateSigningDetails(
        detailsClass: Class<*>,
        currentSigners: Array<Signature>,
        pastSigners: Array<Signature>?,
    ): Any? {
        val sigArrayClass = Array<Signature>::class.java
        val schemeVersion = if (pastSigners != null) SCHEME_VERSION_V3 else SCHEME_VERSION_V2
        val threeArgCtor = (
            reflector.findConstructor(
                detailsClass,
                sigArrayClass,
                Int::class.javaPrimitiveType!!,
                sigArrayClass,
            ) as? AppResult.Success
            )?.data
        if (threeArgCtor != null) {
            val instance = runCatchingResult { threeArgCtor.newInstance(currentSigners, schemeVersion, pastSigners) }
            if (instance is AppResult.Success) return instance.data
        }
        val twoArgCtor = (
            reflector.findConstructor(
                detailsClass,
                sigArrayClass,
                Int::class.javaPrimitiveType!!,
            ) as? AppResult.Success
            )?.data ?: return null
        val fallback = runCatchingResult { twoArgCtor.newInstance(currentSigners, schemeVersion) }
        return (fallback as? AppResult.Success)?.data
    }

    @SuppressLint("WrongConstant")
    private fun tryBuildViaPublicApi35Ctor(
        snapshot: PackageSignatureSnapshot,
        currentSigners: Array<Signature>,
        pastSigners: Array<Signature>?,
    ): SigningInfo? {
        val publicKeys = extractPublicKeys(snapshot.signerCertsBase64)
        val schemeVersion = if (pastSigners != null) SCHEME_VERSION_V3 else SCHEME_VERSION_V2
        val created = runCatchingResult {
            SigningInfo(
                schemeVersion,
                currentSigners.toList(),
                publicKeys,
                pastSigners?.toList().orEmpty(),
            ).takeIf { info -> info.apkContentsSigners?.isNotEmpty() == true }
        }
        return (created as? AppResult.Success)?.data
    }

    private fun extractPublicKeys(certsBase64: List<String>): List<PublicKey> {
        val factory = CertificateFactory.getInstance(CERT_TYPE_X509)
        return decodeSigners(certsBase64).mapNotNull { der ->
            parsePublicKeyOrNull(factory, der)
        }
    }

    private fun parsePublicKeyOrNull(factory: CertificateFactory, der: ByteArray): PublicKey? {
        val parsed = runCatchingResult {
            (factory.generateCertificate(ByteArrayInputStream(der)) as? X509Certificate)?.publicKey
        }
        return (parsed as? AppResult.Success)?.data
    }

    private fun decodeSigners(certsBase64: List<String>): List<ByteArray> {
        val decoder = Base64.getDecoder()
        return certsBase64.mapNotNull { encoded ->
            (runCatchingResult { decoder.decode(encoded).takeIf { it.isNotEmpty() } } as? AppResult.Success)?.data
        }
    }

    companion object {
        const val CODE_BUILD_SIGNATURES_FAILED = "ENG_PKG_SIG_BUILD"
        private const val SIGNING_DETAILS_CLASS = "android.content.pm.SigningDetails"
        private const val CERT_TYPE_X509 = "X.509"
        private const val SCHEME_VERSION_V2 = 2
        private const val SCHEME_VERSION_V3 = 3
    }
}
