import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Properties
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

plugins {
    id("com.android.application")
}

data class WatchHookBuildIdentity(
    val certSha256: String,
    val authKeyHex: String,
)

fun deriveWatchHookIdentity(
    storeFile: File?,
    storePassword: String?,
    keyAlias: String?,
    keyPassword: String?,
    extraSecret: String,
): WatchHookBuildIdentity {
    if (storeFile == null || !storeFile.exists() || storePassword == null || keyAlias == null) {
        return WatchHookBuildIdentity("", "")
    }
    val keyPass = (keyPassword ?: storePassword).toCharArray()
    val storePass = storePassword.toCharArray()
    val ks = listOf("PKCS12", "JKS", KeyStore.getDefaultType()).distinct().firstNotNullOfOrNull { type ->
        runCatching {
            KeyStore.getInstance(type).apply {
                storeFile.inputStream().use { load(it, storePass) }
            }
        }.getOrNull()
    } ?: return WatchHookBuildIdentity("", "")

    val cert = ks.getCertificate(keyAlias) ?: return WatchHookBuildIdentity("", "")
    val privKey = runCatching { ks.getKey(keyAlias, keyPass) }.getOrNull()
        ?: return WatchHookBuildIdentity("", "")
    val privBytes = privKey.encoded ?: return WatchHookBuildIdentity("", "")

    val certSha256 = MessageDigest.getInstance("SHA-256")
        .digest(cert.encoded)
        .joinToString("") { "%02x".format(it) }
    val mac = Mac.getInstance("HmacSHA256").apply {
        init(SecretKeySpec(privBytes, "HmacSHA256"))
    }
    val authKeyHex = mac.doFinal("wearbridge-watchlink-auth-v2|$certSha256|$extraSecret".toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    return WatchHookBuildIdentity(certSha256 = certSha256, authKeyHex = authKeyHex)
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

fun resolveSetting(envName: String, propName: String): String? =
    System.getenv(envName)?.trim()?.takeIf { it.isNotEmpty() }
        ?: providers.gradleProperty(propName).orNull?.trim()?.takeIf { it.isNotEmpty() }
        ?: localProps.getProperty(propName)?.trim()?.takeIf { it.isNotEmpty() }

android {
    namespace = "com.alfred.wearbridge.watchhook"
    compileSdk = 37

    defaultConfig {
        applicationId = "cn.com.nameidi.wearbridge.watchhook"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
    }

    val releaseStorePath = resolveSetting("SIGNING_STORE_FILE", "signing.storeFile")
    val releaseStoreFile = releaseStorePath?.let(::file)?.takeIf { it.exists() }
    val releaseStorePassword = resolveSetting("SIGNING_STORE_PASSWORD", "signing.storePassword")
    val releaseKeyAlias = resolveSetting("SIGNING_KEY_ALIAS", "signing.keyAlias")
    val releaseKeyPassword = resolveSetting("SIGNING_KEY_PASSWORD", "signing.keyPassword")
    val watchLinkSecret = resolveSetting("WATCHLINK_SECRET", "watchlink.secret").orEmpty()

    signingConfigs {
        if (releaseStoreFile != null && releaseStorePassword != null && releaseKeyAlias != null) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword ?: releaseStorePassword
            }
        }
    }

    val debugSigning = signingConfigs.getByName("debug")
    val debugIdentity = deriveWatchHookIdentity(
        storeFile = debugSigning.storeFile,
        storePassword = debugSigning.storePassword,
        keyAlias = debugSigning.keyAlias,
        keyPassword = debugSigning.keyPassword,
        extraSecret = watchLinkSecret,
    )
    val hasReleaseSigning = signingConfigs.findByName("release") != null
    val releaseIdentity = if (hasReleaseSigning) {
        deriveWatchHookIdentity(
            storeFile = releaseStoreFile,
            storePassword = releaseStorePassword,
            keyAlias = releaseKeyAlias,
            keyPassword = releaseKeyPassword,
            extraSecret = watchLinkSecret,
        )
    } else {
        debugIdentity
    }

    buildTypes {
        debug {
            buildConfigField("String", "WATCHLINK_AUTH_KEY", "\"${debugIdentity.authKeyHex}\"")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: debugSigning
            buildConfigField("String", "WATCHLINK_AUTH_KEY", "\"${releaseIdentity.authKeyHex}\"")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    compileOnly(project(":xposed-stub"))
    implementation("com.google.android.gms:play-services-wearable:20.0.1")
}
