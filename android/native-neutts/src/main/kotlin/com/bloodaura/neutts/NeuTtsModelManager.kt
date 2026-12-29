package com.bloodaura.neutts

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Live download progress for Natural voice settings. */
data class NeuTtsDownloadProgress(
    val fileName: String,
    val fileIndex: Int,
    val fileCount: Int,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val overallFraction: Float,
)

sealed interface NeuTtsInstallState {
    data object Checking : NeuTtsInstallState

    data class NotInstalled(
        val missingModelFiles: List<String>,
        val dataDirReady: Boolean,
        val bundledVoiceCount: Int,
    ) : NeuTtsInstallState

    data class Preparing(val message: String) : NeuTtsInstallState

    data class Downloading(
        val file: String,
        val fileIndex: Int,
        val fileCount: Int,
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val overallFraction: Float,
    ) : NeuTtsInstallState

    data class Verifying(val file: String, val overallFraction: Float) : NeuTtsInstallState

    data class Ready(
        val modelDir: File,
        val modelFilesPresent: Boolean,
        val stockVoiceIds: Set<String>,
        val hasVoiceEncoder: Boolean,
        val hasJapaneseDictionary: Boolean,
        val usingFallback: Boolean,
        val engineVersion: String,
    ) : NeuTtsInstallState {
        val voiceFileCount: Int get() = stockVoiceIds.size
    }

    data class Error(val message: String, val installed: Ready? = null) : NeuTtsInstallState

    /** An interrupted add-on download must not disable working voices. */
    fun installedFiles(): Ready? = when (this) {
        is Ready -> this
        is Error -> installed
        else -> null
    }
}

data class NeuTtsDownloadOptions(
    val includeVoiceEncoder: Boolean = true,
    val includeJapaneseDictionary: Boolean = true,
    val voiceIds: List<String> = NeuTtsCatalog.voices.map { it.id },
    val overwriteExisting: Boolean = false,
)

/**
 * Manages NeuTTS Mini 1 model files on-device.
 *
 * Layout under `filesDir/neutts/`:
 *   - `neutts-data/`   text front-end data copied from the APK/AAR assets
 *   - `neutts-backbone-q8_0.gguf`, `neutts-decoder-q8_0.gguf` (gated HF download)
 *   - `neutts-voice-encoder-q8_0.gguf` (optional, for 5-8 s local voice cloning)
 *   - `voices/<id>.mtv` stock voices (public GitHub raw, also bundleable in assets)
 *   - `japanese/`      Japanese dictionary for `language == "ja"` (optional)
 *   - `cloned_voices/` user-cloned `.mtv` + `.meta.json` sidecars
 *
 * The Hugging Face token is supplied by the user at call time, used only in the
 * `Authorization` header for `huggingface.co`, and never stored or hardcoded.
 */
class NeuTtsModelManager private constructor(
    private val filesDir: File,
    private val assetOpener: ((String) -> InputStream?)?,
    private val assetLister: ((String) -> List<String>?)?,
    httpClient: OkHttpClient?,
    deferInspection: Boolean,
) {
    private val client by lazy { httpClient ?: defaultHttpClient() }

    constructor(
        context: Context,
        httpClient: OkHttpClient? = null,
        deferInspection: Boolean = false,
    ) : this(
        filesDir = (context.applicationContext ?: context).filesDir,
        assetOpener = { path -> try { context.assets.open(path) } catch (_: Throwable) { null } },
        assetLister = { path -> try { context.assets.list(path)?.toList() } catch (_: Throwable) { null } },
        httpClient = httpClient,
        deferInspection = deferInspection,
    )

    val rootDir: File = File(filesDir, "neutts")
    val dataDir: File = File(rootDir, NeuTtsCatalog.ASSET_DATA_DIR)
    val voicesDir: File = File(rootDir, "voices")
    val japaneseDir: File = File(rootDir, NeuTtsCatalog.ASSET_JAPANESE_DIR)
    val clonedVoicesDir: File = File(rootDir, "cloned_voices")

    val backboneFile: File = File(rootDir, NeuTtsCatalog.FILE_BACKBONE)
    val decoderFile: File = File(rootDir, NeuTtsCatalog.FILE_DECODER)
    val encoderFile: File = File(rootDir, NeuTtsCatalog.FILE_VOICE_ENCODER)

    // Voice-only and full installs share destinations, progress, and staging files.
    private val installLock = Mutex()
    private val _state = MutableStateFlow<NeuTtsInstallState>(NeuTtsInstallState.Checking)
    val state: StateFlow<NeuTtsInstallState> = _state.asStateFlow()

    private val _progress = MutableStateFlow<NeuTtsDownloadProgress?>(null)
    val progress: StateFlow<NeuTtsDownloadProgress?> = _progress.asStateFlow()

    init {
        if (!deferInspection) refreshState()
    }

    /** Read the catalog off the launch thread, without racing a newer install or repair. */
    suspend fun checkInstalledFiles() {
        install("Could not read the installed voice files.") {
            if (_state.value !== NeuTtsInstallState.Checking) return@install
            // Sideloaded weights may rely on voices packaged with the APK.
            if (NeuTtsNativeBridge.isNativeEngineAvailable && backboneFile.isFile && decoderFile.isFile) {
                copyBundledAssets(force = false)
            }
            refreshState()
        }
    }

    // ----------------------------- paths -----------------------------

    fun stockVoiceFile(voiceId: String): File = File(voicesDir, "$voiceId.mtv")

    fun clonedVoiceFile(voiceId: String): File = File(clonedVoicesDir, "$voiceId.mtv")

    fun voiceFile(voice: NeuTtsVoice): File =
        if (voice.isCloned) File(clonedVoicesDir, voice.fileName) else File(voicesDir, voice.fileName)

    fun findVoiceFile(voiceId: String): File? {
        val id = voiceId.lowercase()
        val stock = File(voicesDir, "$id.mtv")
        if (stock.isFile) return stock
        val cloned = File(clonedVoicesDir, "$id.mtv")
        if (cloned.isFile) return cloned
        return null
    }

    fun availableVoiceFiles(): List<File> =
        (voicesDir.listFiles(java.io.FileFilter { f -> f.isFile && f.name.endsWith(".mtv") })?.toList().orEmpty() +
            clonedVoicesDir.listFiles(java.io.FileFilter { f -> f.isFile && f.name.endsWith(".mtv") })?.toList().orEmpty())
            .sortedBy { it.name }

    fun inspectInstall(): NeuTtsInstallState {
        val missing = buildList {
            if (!isGgufFile(backboneFile)) add(NeuTtsCatalog.FILE_BACKBONE)
            if (!isGgufFile(decoderFile)) add(NeuTtsCatalog.FILE_DECODER)
        }
        val modelPresent = missing.isEmpty()
        val voiceFiles = voicesDir.listFiles().orEmpty().mapNotNullTo(linkedSetOf()) { file ->
            val voice = NeuTtsCatalog.voiceById[file.nameWithoutExtension]
            if (voice != null && file.name == voice.fileName && isMtvFile(file)) voice.id else null
        }
        val hasEncoder = isGgufFile(encoderFile)
        val hasJapanese = NeuTtsCatalog.JAPANESE_DICTIONARY_FILES.all { name ->
            val file = File(japaneseDir, name)
            file.isFile && file.length() > 0L
        }
        val usingFallback = !NeuTtsNativeBridge.isNativeEngineAvailable
        if (!modelPresent && !usingFallback) {
            return NeuTtsInstallState.NotInstalled(
                missingModelFiles = missing,
                dataDirReady = dataDir.isDirectory && dataDir.listFiles().orEmpty().isNotEmpty(),
                bundledVoiceCount = voiceFiles.size,
            )
        }
        return NeuTtsInstallState.Ready(
            modelDir = rootDir,
            modelFilesPresent = modelPresent,
            stockVoiceIds = voiceFiles,
            hasVoiceEncoder = hasEncoder,
            hasJapaneseDictionary = hasJapanese,
            usingFallback = usingFallback,
            engineVersion = NeuTtsNativeBridge.version(),
        )
    }

    fun refreshState(): NeuTtsInstallState {
        val next = inspectInstall()
        _state.value = next
        return next
    }

    // --------------------------- assets copy ---------------------------

    /**
     * Copies `neutts-data` (and any bundled `japanese/` dictionary or `.mtv` voices)
     * from the APK assets into `filesDir/neutts`. Android assets are not files, so
     * the native library needs this one-time copy.
     */
    suspend fun ensureBundledAssets(force: Boolean = false): File = installLock.withLock {
        withContext(Dispatchers.IO) { copyBundledAssets(force).also { refreshState() } }
    }

    private fun copyBundledAssets(force: Boolean): File {
        rootDir.mkdirs()
        copyAssetEntry(NeuTtsCatalog.ASSET_DATA_DIR, dataDir, force)
        copyAssetEntry(NeuTtsCatalog.ASSET_JAPANESE_DIR, japaneseDir, force)

        // Bundleable voices: assets/<id>.mtv, assets/neutts/<id>.mtv or assets/neutts/voices/<id>.mtv
        assetLister?.invoke("").orEmpty().filter { it.endsWith(".mtv") }.forEach { name ->
            copyAssetEntry(name, File(voicesDir, name), force)
        }
        assetLister?.invoke("neutts").orEmpty()
            .filter { it.endsWith(".mtv") }
            .forEach { name -> copyAssetEntry("neutts/$name", File(voicesDir, name), force) }
        assetLister?.invoke("neutts/voices").orEmpty()
            .filter { it.endsWith(".mtv") }
            .forEach { name -> copyAssetEntry("neutts/voices/$name", File(voicesDir, name), force) }
        return rootDir
    }

    private fun copyAssetEntry(assetPath: String, target: File, overwrite: Boolean) {
        val children = assetLister?.invoke(assetPath)
        if (!children.isNullOrEmpty()) {
            target.mkdirs()
            children.forEach { child ->
                copyAssetEntry("$assetPath/$child", File(target, child), overwrite)
            }
            return
        }
        // Leaf (file) — directories can also list as empty; opener returns null for those.
        val shouldCopy = overwrite || !target.isFile || target.length() == 0L
        if (!shouldCopy) return
        val input = assetOpener?.invoke(assetPath) ?: return
        try {
            input.use { stream ->
                target.parentFile?.mkdirs()
                val temp = File(target.parentFile, "${target.name}.part")
                try {
                    temp.outputStream().use { output -> stream.copyTo(output) }
                    replaceFile(temp, target)
                } finally {
                    temp.delete()
                }
            }
        } catch (_: IOException) {
            // Ignore unreadable/empty assets.
        }
    }

    // --------------------------- downloading ---------------------------

    /**
     * Downloads the gated Hugging Face NeuTTS Mini 1 Q8_0 model files plus stock voices
     * using a user-supplied Hugging Face read token.
     */
    suspend fun downloadModel(
        hfToken: String,
        options: NeuTtsDownloadOptions = NeuTtsDownloadOptions(),
    ): Result<NeuTtsInstallState.Ready> = install("NeuTTS model download failed") {
        require(hfToken.isNotBlank()) {
            "A Hugging Face read token is required. Accept the license at https://huggingface.co/${NeuTtsCatalog.HF_REPO_ID} first."
        }
        _state.value = NeuTtsInstallState.Preparing("Checking Hugging Face license access")
        val manifest = fetchShaManifest(hfToken)

        val specs = buildList {
            add(FileSpec(NeuTtsCatalog.FILE_BACKBONE, NeuTtsCatalog.FILE_BACKBONE, backboneFile, NeuTtsCatalog.APPROX_BACKBONE_BYTES, Source.HUGGING_FACE, FileKind.GGUF))
            add(FileSpec(NeuTtsCatalog.FILE_DECODER, NeuTtsCatalog.FILE_DECODER, decoderFile, NeuTtsCatalog.APPROX_DECODER_BYTES, Source.HUGGING_FACE, FileKind.GGUF))
            if (options.includeVoiceEncoder) {
                add(FileSpec(NeuTtsCatalog.FILE_VOICE_ENCODER, NeuTtsCatalog.FILE_VOICE_ENCODER, encoderFile, NeuTtsCatalog.APPROX_ENCODER_BYTES, Source.HUGGING_FACE, FileKind.GGUF))
            }
            if (options.includeJapaneseDictionary) {
                val perFile = NeuTtsCatalog.APPROX_JAPANESE_BYTES / NeuTtsCatalog.JAPANESE_DICTIONARY_FILES.size
                NeuTtsCatalog.JAPANESE_DICTIONARY_FILES.forEach { name ->
                    add(
                        FileSpec(
                            "japanese/$name",
                            "japanese/$name",
                            File(japaneseDir, name),
                            perFile,
                            Source.HUGGING_FACE,
                            if (name.endsWith(".dic") || name.endsWith(".bin")) FileKind.BINARY else FileKind.TEXT,
                        ),
                    )
                }
            }
            options.voiceIds.distinct().forEach { rawId ->
                val voice = NeuTtsCatalog.voice(rawId) ?: return@forEach
                add(
                    FileSpec(
                        voice.fileName,
                        "${NeuTtsCatalog.VOICE_DOWNLOAD_BASE}/${voice.fileName}",
                        stockVoiceFile(voice.id),
                        NeuTtsCatalog.APPROX_VOICE_BYTES,
                        Source.GITHUB,
                        FileKind.VOICE_MTV,
                    ),
                )
            }
        }
        downloadSpecs(specs, hfToken, manifest, options.overwriteExisting)
        copyBundledAssets(force = false)
        refreshState() as? NeuTtsInstallState.Ready
            ?: throw IOException("Model download finished but required files are still missing")
    }

    /** Downloads stock `.mtv` voices from Neuphonic's public GitHub repository (no token needed). */
    suspend fun downloadVoices(
        voiceIds: List<String> = NeuTtsCatalog.voices.map { it.id },
        overwrite: Boolean = false,
    ): Result<Int> = install("Voice download failed") {
        val specs = voiceIds.distinct().mapNotNull { rawId ->
            val voice = NeuTtsCatalog.voice(rawId) ?: return@mapNotNull null
            FileSpec(
                voice.fileName,
                "${NeuTtsCatalog.VOICE_DOWNLOAD_BASE}/${voice.fileName}",
                stockVoiceFile(voice.id),
                NeuTtsCatalog.APPROX_VOICE_BYTES,
                Source.GITHUB,
                FileKind.VOICE_MTV,
            )
        }
        downloadSpecs(specs, hfToken = null, manifest = emptyMap(), overwrite = overwrite)
        refreshState()
        specs.size
    }

    private suspend fun <T> install(message: String, block: suspend () -> T): Result<T> = installLock.withLock {
        withContext(Dispatchers.IO) {
            try {
                Result.success(block())
            } catch (c: CancellationException) {
                refreshState()
                throw c
            } catch (e: Exception) {
                val installed = (inspectInstall() as? NeuTtsInstallState.Ready)?.takeIf { it.modelFilesPresent }
                val detail = when (e) {
                    is UnknownHostException, is ConnectException -> "Check your internet connection and try again."
                    is SocketTimeoutException -> "The server took too long to respond. Try again in a moment."
                    else -> e.message ?: message
                }
                _state.value = NeuTtsInstallState.Error(detail, installed)
                Result.failure(e)
            } finally {
                _progress.value = null
            }
        }
    }

    // Cancellation must interrupt a blocked socket as well as stop the file copy.
    private suspend fun <T> Call.readCancellable(read: suspend (Response) -> T): T = supervisorScope {
        val request = async(Dispatchers.IO) { execute().use { read(it) } }
        try {
            request.await()
        } finally {
            if (!request.isCompleted) this@readCancellable.cancel()
        }
    }

    private fun replaceFile(temp: File, target: File) {
        // Both files are in the same directory. Never delete a working install first.
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private suspend fun downloadSpecs(
        specs: List<FileSpec>,
        hfToken: String?,
        manifest: Map<String, String>,
        overwrite: Boolean,
    ) {
        if (specs.isEmpty()) return
        rootDir.mkdirs()
        val totalApprox = specs.sumOf { it.approxBytes }.coerceAtLeast(1L)
        var completedApprox = 0L

        specs.forEachIndexed { index, spec ->
            currentCoroutineContext().ensureActive()
            val fractionBase = completedApprox.toFloat() / totalApprox.toFloat()
            val weight = spec.approxBytes.toFloat() / totalApprox.toFloat()

            spec.targetFile.parentFile?.mkdirs()

            val existingOk = !overwrite && spec.targetFile.isFile && spec.targetFile.length() > 0L
            if (existingOk) {
                val expected = expectedSha(spec, manifest)
                val hashOk = expected == null || sha256Hex(spec.targetFile).equals(expected, ignoreCase = true)
                val structureOk = when (spec.kind) {
                    FileKind.GGUF -> isGgufFile(spec.targetFile)
                    FileKind.VOICE_MTV -> isMtvFile(spec.targetFile)
                    else -> true
                }
                if (hashOk && structureOk) {
                    completedApprox += spec.approxBytes
                    val overall = (completedApprox.toFloat() / totalApprox.toFloat()).coerceIn(0f, 1f)
                    _progress.value = NeuTtsDownloadProgress(
                        spec.fileName, index, specs.size, spec.targetFile.length(), spec.targetFile.length(), overall,
                    )
                    _state.value = NeuTtsInstallState.Downloading(
                        spec.fileName, index, specs.size, spec.targetFile.length(), spec.targetFile.length(), overall,
                    )
                    return@forEachIndexed
                }
            }

            val url = when (spec.source) {
                Source.HUGGING_FACE -> "${NeuTtsCatalog.HF_RESOLVE_BASE}/${spec.remotePath}"
                Source.GITHUB -> spec.remotePath
            }
            _state.value = NeuTtsInstallState.Preparing("Downloading ${spec.fileName}")
            val requestBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", "BloodAura/1.0 (Android XR NeuTTS)")
                .header("Accept", "*/*")
            // Never leak the Hugging Face token to GitHub or any other host.
            if (spec.source == Source.HUGGING_FACE && !hfToken.isNullOrBlank()) {
                requestBuilder.header("Authorization", "Bearer ${hfToken.trim()}")
            }

            val temp = File(spec.targetFile.parentFile, "${spec.targetFile.name}.part")
            if (temp.exists()) temp.delete()

            try {
                val expected = expectedSha(spec, manifest)
                val digest = expected?.let { MessageDigest.getInstance("SHA-256") }
                client.newCall(requestBuilder.build()).readCancellable { response ->
                    if (!response.isSuccessful) {
                        val code = response.code
                        val hint = when {
                            spec.source == Source.HUGGING_FACE && (code == 401 || code == 403) ->
                                "Hugging Face denied access ($code). Accept the NeuTTS Mini 1 license at https://huggingface.co/${NeuTtsCatalog.HF_REPO_ID} and use a read token with access to gated repos."
                            spec.source == Source.HUGGING_FACE && code == 404 ->
                                "Model file ${spec.remotePath} was not found on Hugging Face ($code)."
                            spec.source == Source.GITHUB && code == 404 ->
                                "Voice file ${spec.fileName} was not found on GitHub ($code)."
                            else -> "Download failed for ${spec.fileName} (HTTP $code)"
                        }
                        throw IOException(hint)
                    }
                    val body = response.body ?: throw IOException("Empty response for ${spec.fileName}")
                    val declaredLength = body.contentLength()
                    val contentLength = declaredLength.takeIf { it > 0L } ?: spec.approxBytes
                    val buffer = ByteArray(64 * 1024)
                    var downloaded = 0L
                    var lastUiUpdate = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(temp).use { output ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                digest?.update(buffer, 0, read)
                                downloaded += read
                                val now = System.currentTimeMillis()
                                if (now - lastUiUpdate >= 120L || downloaded == declaredLength) {
                                    lastUiUpdate = now
                                    val fileFraction = (downloaded.toFloat() / contentLength.toFloat()).coerceIn(0f, 1f)
                                    val overall = (fractionBase + weight * fileFraction).coerceIn(0f, 1f)
                                    val progress = NeuTtsDownloadProgress(
                                        spec.fileName, index, specs.size, downloaded, contentLength, overall,
                                    )
                                    _progress.value = progress
                                    _state.value = NeuTtsInstallState.Downloading(
                                        spec.fileName, index, specs.size, downloaded, contentLength, overall,
                                    )
                                }
                            }
                            output.flush()
                        }
                    }
                    if (declaredLength > 0L && downloaded != declaredLength) {
                        throw IOException(
                            "Download of ${spec.fileName} was interrupted: expected $declaredLength bytes, got $downloaded",
                        )
                    }
                }

                // Structural checks catch HTML/JSON error pages and LFS pointer text.
                when (spec.kind) {
                    FileKind.GGUF -> if (!isGgufFile(temp)) {
                        throw IOException("${spec.fileName} is not a valid GGUF model file (bad magic). Check your Hugging Face token and license acceptance.")
                    }
                    FileKind.VOICE_MTV -> if (!isMtvFile(temp)) {
                        throw IOException("${spec.fileName} is not a complete NeuTTS voice (.mtv).")
                    }
                    FileKind.BINARY, FileKind.TEXT -> if (temp.length() == 0L) {
                        throw IOException("${spec.fileName} downloaded empty.")
                    }
                }

                // Hash in the copy loop to avoid rereading each file from storage.
                if (digest != null) {
                    _state.value = NeuTtsInstallState.Verifying(spec.fileName, fractionBase + weight)
                    val actual = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actual.equals(expected, ignoreCase = true)) {
                        throw IOException("SHA-256 mismatch for ${spec.fileName}: expected $expected, got $actual")
                    }
                }

                currentCoroutineContext().ensureActive()
                replaceFile(temp, spec.targetFile)
                completedApprox += spec.approxBytes
                val overall = (completedApprox.toFloat() / totalApprox.toFloat()).coerceIn(0f, 1f)
                _progress.value = NeuTtsDownloadProgress(
                    spec.fileName, index, specs.size, spec.targetFile.length(), spec.targetFile.length(), overall,
                )
            } catch (t: Throwable) {
                if (temp.exists()) temp.delete()
                throw t
            }
        }
        _progress.value = null
    }

    private fun expectedSha(spec: FileSpec, manifest: Map<String, String>): String? =
        manifest[spec.remotePath] ?: manifest[spec.fileName] ?: manifest[spec.fileName.substringAfterLast('/')]

    private suspend fun fetchShaManifest(hfToken: String): Map<String, String> {
        return try {
            val request = Request.Builder()
                .url("${NeuTtsCatalog.HF_RESOLVE_BASE}/${NeuTtsCatalog.FILE_SHA256SUMS}")
                .header("Authorization", "Bearer ${hfToken.trim()}")
                .header("User-Agent", "BloodAura/1.0 (Android XR NeuTTS)")
                .build()
            client.newCall(request).readCancellable { response ->
                if (response.isSuccessful) parseSha256Sums(response.body?.string().orEmpty()) else emptyMap()
            }
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            emptyMap()
        }
    }

    /** Verifies downloaded files against SHA256SUMS if reachable, plus structural checks. Returns problems found. */
    suspend fun verifyModelFiles(hfToken: String? = null): List<String> = withContext(Dispatchers.IO) {
        val problems = mutableListOf<String>()
        val manifest = if (!hfToken.isNullOrBlank()) fetchShaManifest(hfToken) else emptyMap()
        if (!isGgufFile(backboneFile)) problems += "${NeuTtsCatalog.FILE_BACKBONE} missing or not a GGUF file"
        if (!isGgufFile(decoderFile)) problems += "${NeuTtsCatalog.FILE_DECODER} missing or not a GGUF file"
        if (encoderFile.isFile && !isGgufFile(encoderFile)) problems += "${NeuTtsCatalog.FILE_VOICE_ENCODER} is not a GGUF file"
        manifest[NeuTtsCatalog.FILE_BACKBONE]?.let { expected ->
            if (backboneFile.isFile && !sha256Hex(backboneFile).equals(expected, ignoreCase = true)) {
                problems += "${NeuTtsCatalog.FILE_BACKBONE} failed SHA-256 verification"
            }
        }
        manifest[NeuTtsCatalog.FILE_DECODER]?.let { expected ->
            if (decoderFile.isFile && !sha256Hex(decoderFile).equals(expected, ignoreCase = true)) {
                problems += "${NeuTtsCatalog.FILE_DECODER} failed SHA-256 verification"
            }
        }
        problems
    }

    /** Removes downloaded model binaries (keeps neutts-data, cloned voices). */
    fun removeDownloadedModelFiles() {
        backboneFile.delete()
        decoderFile.delete()
        encoderFile.delete()
        japaneseDir.deleteRecursively()
        voicesDir.deleteRecursively()
        _progress.value = null
        refreshState()
    }

    private enum class Source { HUGGING_FACE, GITHUB }
    private enum class FileKind { GGUF, VOICE_MTV, BINARY, TEXT }

    private data class FileSpec(
        val fileName: String,
        val remotePath: String,
        val targetFile: File,
        val approxBytes: Long,
        val source: Source,
        val kind: FileKind,
    )

    companion object {
        /** Filesystem-backed instance for JVM unit tests (no Android assets). */
        fun forTesting(
            filesDir: File = File(System.getProperty("java.io.tmpdir") ?: "/tmp", "bloodaura-neutts-test"),
            httpClient: OkHttpClient? = null,
            deferInspection: Boolean = false,
        ): NeuTtsModelManager = NeuTtsModelManager(
            filesDir = filesDir,
            assetOpener = null,
            assetLister = null,
            httpClient = httpClient,
            deferInspection = deferInspection,
        )

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .build()

        fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        /**
         * Parses a Hugging Face `SHA256SUMS` file: lines of `<64-hex>  <path>`.
         * Handles optional `*` binary marker and `./` prefix.
         */
        fun parseSha256Sums(text: String): Map<String, String> {
            val result = linkedMapOf<String, String>()
            text.lineSequence().forEach { raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEach
                val parts = line.split(Regex("\\s+"), limit = 2)
                if (parts.size != 2) return@forEach
                val hash = parts[0].trim().lowercase()
                if (hash.length != 64 || !hash.all { it in '0'..'9' || it in 'a'..'f' }) return@forEach
                val name = parts[1].trim().removePrefix("*").removePrefix("./").trim()
                if (name.isNotEmpty()) result[name] = hash
            }
            return result
        }

        /** MTV1 stores a 16-byte header, 512 floats per frame and a stream of 32-bit events. */
        fun isMtvFile(file: File): Boolean {
            if (!file.isFile) return false
            return try {
                val bytes = ByteArray(16)
                file.inputStream().use { java.io.DataInputStream(it).readFully(bytes) }
                val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                if (header.int != 0x3156544d) return false // "MTV1"
                val frames = header.int
                val width = header.int
                val events = header.int
                frames > 0 && width == 512 && events >= frames &&
                    file.length() >= 16L + (frames.toLong() * width + events) * 4L
            } catch (_: IOException) {
                false
            }
        }

        fun isGgufFile(file: File): Boolean {
            if (!file.isFile || file.length() < 8L) return false
            return runCatching {
                val header = ByteArray(4)
                file.inputStream().use { input -> if (input.read(header) != 4) return false }
                header[0] == 'G'.code.toByte() &&
                    header[1] == 'G'.code.toByte() &&
                    header[2] == 'U'.code.toByte() &&
                    header[3] == 'F'.code.toByte()
            }.getOrDefault(false)
        }
    }
}

/** Reads a stream fully into a byte array without leaking the stream. */
internal fun InputStream.readAllBytesCompat(): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}
