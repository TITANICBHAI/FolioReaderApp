package com.tbtechs.folioreader.tools

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.LruCache
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tbtechs.folioreader.data.describeFile
import com.tbtechs.folioreader.doc.DocumentOpener
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt

class PicturesModel(application: Application) : AndroidViewModel(application) {
    private val context get() = getApplication<Application>()
    private var nextId = 1L
    private var job: Job? = null

    private val itemState = MutableStateFlow<List<Picture>>(emptyList())
    private val optionState = MutableStateFlow(ImageOptions())
    private val workState = MutableStateFlow<Work>(Work.Idle)

    val items: StateFlow<List<Picture>> get() = itemState
    val options: StateFlow<ImageOptions> get() = optionState
    val work: StateFlow<Work> get() = workState

    private val thumbnails = object : LruCache<Long, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap) = value.allocationByteCount
    }

    // Two at a time keeps a long list from starting a hundred decoders.
    private val decoders: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(2)

    private val estimateState = MutableStateFlow<Estimate>(Estimate.None)
    val estimate: StateFlow<Estimate> get() = estimateState
    private val estimator = Dispatchers.IO.limitedParallelism(1)

    init {
        viewModelScope.launch {
            val idle = workState.map { it !is Work.Running }.distinctUntilChanged()
            combine(itemState, optionState, idle) { pictures, chosen, free -> Triple(pictures, chosen, free) }
                .collectLatest { (pictures, chosen, free) ->
                    if (pictures.isEmpty() || !free) {
                        estimateState.value = Estimate.None
                        return@collectLatest
                    }
                    estimateState.value = Estimate.Working
                    delay(400)
                    estimateState.value = withContext(estimator) {
                        try {
                            val (bytes, guess) = PicturePdf.estimate(context, pictures, chosen) { ensureActive() }
                            Estimate.Size(bytes, guess, 0, 0, emptyList())
                        } catch (e: IOException) {
                            Estimate.None
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: RuntimeException) {
                            Estimate.None
                        } catch (e: OutOfMemoryError) {
                            Estimate.None
                        }
                    }
                }
        }
    }

    fun add(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val added = withContext(Dispatchers.IO) {
                uris.map { uri ->
                    val (name, size) = describeFile(context, uri)
                    Picture(nextId++, uri, name, size)
                }
            }
            itemState.update { it + added }
        }
    }

    private val photoFolder get() = File(context.cacheDir, "camera")

    private fun isPhoto(uri: Uri) = uri.scheme == "file" && uri.path?.startsWith(photoFolder.path + "/") == true

    /** An empty file for the camera to put a photo in. */
    fun newPhoto(): File {
        photoFolder.mkdirs()
        return File.createTempFile("photo", ".jpg", photoFolder)
    }

    /** Adds what the camera put in [file]; an empty file means no photo was taken. */
    fun addPhoto(file: File) {
        if (file.length() == 0L) {
            file.delete()
            return
        }
        itemState.update { list ->
            val number = list.count { isPhoto(it.uri) } + 1
            list + Picture(nextId++, Uri.fromFile(file), "Photo $number", file.length())
        }
    }

    fun move(id: Long, by: Int) {
        itemState.update { list ->
            val from = list.indexOfFirst { it.id == id }
            val to = from + by
            if (from < 0 || to !in list.indices) {
                list
            } else {
                list.toMutableList().also { it.add(to, it.removeAt(from)) }
            }
        }
    }

    fun remove(id: Long) {
        itemState.value.firstOrNull { it.id == id && isPhoto(it.uri) }?.uri?.path?.let { File(it).delete() }
        itemState.update { list -> list.filterNot { it.id == id } }
        thumbnails.remove(id)
    }

    fun change(update: (ImageOptions) -> ImageOptions) {
        optionState.update(update)
    }

    fun cached(picture: Picture): Bitmap? = thumbnails.get(picture.id)

    /** A small picture of the picture, upright; null if it cannot be read. */
    suspend fun thumbnail(picture: Picture): Bitmap? {
        thumbnails.get(picture.id)?.let { return it }
        return withContext(decoders) {
            try {
                val source = ImageDecoder.createSource(context.contentResolver, picture.uri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > THUMBNAIL_SIDE) {
                        val scale = THUMBNAIL_SIDE.toFloat() / longest
                        decoder.setTargetSize(
                            maxOf(1, (info.size.width * scale).roundToInt()),
                            maxOf(1, (info.size.height * scale).roundToInt()),
                        )
                    }
                }.also { thumbnails.put(picture.id, it) }
            } catch (e: IOException) {
                null
            } catch (e: RuntimeException) {
                null
            } catch (e: OutOfMemoryError) {
                null
            }
        }
    }

    fun create(fileName: String) {
        val list = itemState.value
        if (list.isEmpty() || workState.value is Work.Running) return
        val chosen = optionState.value
        workState.value = Work.Running(0, list.size)
        job = viewModelScope.launch {
            try {
                workState.value = withContext(Dispatchers.IO) {
                    val output = try {
                        PendingPdf.create(context, fileName)
                    } catch (e: IOException) {
                        return@withContext Work.Failed(DocumentOpener.explain(e))
                    }
                    try {
                        val report = PicturePdf.convert(
                            context, list, chosen, output::openForWriting, memoryBudget(context),
                            shouldStop = { !isActive },
                            onProgress = { done -> workState.value = Work.Running(done, list.size) },
                        )
                        val saved = output.commit()
                        val left = report.skipped.size
                        val note = if (left == 0) null else {
                            if (left == 1) "1 picture couldn’t be read and was left out."
                            else "$left pictures couldn’t be read and were left out."
                        }
                        Work.Done(saved, note)
                    } catch (e: CancellationException) {
                        output.abandon()
                        throw e
                    } catch (e: TooMuchDataException) {
                        output.abandon()
                        Work.Failed(
                            "These pictures are too large to put into one PDF on this phone. " +
                                "Choose Small quality, or make the PDF in two parts.",
                        )
                    } catch (e: IOException) {
                        output.abandon()
                        Work.Failed(DocumentOpener.explain(e))
                    } catch (e: RuntimeException) {
                        output.abandon()
                        Work.Failed(DocumentOpener.explain(e))
                    } catch (e: OutOfMemoryError) {
                        output.abandon()
                        Work.Failed(DocumentOpener.explain(e))
                    }
                }
            } catch (e: CancellationException) {
                workState.value = Work.Idle
                throw e
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    fun dismissWork() {
        if (workState.value !is Work.Running) workState.value = Work.Idle
    }

    fun reset() {
        if (workState.value is Work.Running) return
        itemState.value = emptyList()
        workState.value = Work.Idle
        thumbnails.evictAll()
        photoFolder.deleteRecursively()
    }

    private companion object {
        const val THUMBNAIL_SIDE = 240
    }
}
