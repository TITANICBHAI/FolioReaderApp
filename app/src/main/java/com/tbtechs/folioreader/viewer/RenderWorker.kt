package com.tbtechs.folioreader.viewer

import android.graphics.Bitmap
import android.util.Log
import android.util.LruCache
import com.tbtechs.folioreader.doc.Document
import com.tbtechs.folioreader.doc.PageLink
import com.tbtechs.folioreader.doc.TextPage
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** [zoom] is the zoom in thousandths, or 0 for the whole-page picture drawn under the tiles. */
internal data class TileKey(val page: Int, val zoom: Int, val column: Int, val row: Int)

internal sealed interface Job {
    /** Draw part of a page: the [width] x [height] window at ([left], [top]) of the page scaled to fit. */
    data class Picture(
        val key: TileKey, val width: Int, val height: Int,
        val left: Int, val top: Int, val pageWidth: Int, val pageHeight: Int,
    ) : Job

    /** Read the text and links of a page. */
    data class Details(val page: Int) : Job
}

internal class PageDetails(val text: TextPage, val links: List<PageLink>)

/**
 * The one thread that touches the open document for the viewer. The view tells it what it wants,
 * most urgent first; work nobody wants any more is cancelled.
 */
internal class RenderWorker(
    private val document: Document,
    private val pictures: LruCache<TileKey, Bitmap>,
    private val onPicture: () -> Unit,
    private val onDetails: (Int, PageDetails) -> Unit,
) : Thread("folio-render") {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var wanted: List<Job> = emptyList()
    private val tasks = ArrayDeque<() -> Unit>()
    private val failed = HashSet<TileKey>()
    private val described = HashSet<Int>()
    private var running: Job? = null
    private var cancelled = false
    @Volatile private var stopped = false

    init {
        priority = NORM_PRIORITY - 1
        start()
    }

    fun want(jobs: List<Job>) {
        lock.withLock {
            wanted = jobs
            val current = running
            if (current is Job.Picture && !cancelled && current !in jobs) {
                cancelled = true
                document.cancelRender()
            }
            changed.signalAll()
        }
    }

    /** Runs [task] on this thread ahead of any drawing. */
    fun execute(task: () -> Unit) {
        lock.withLock {
            tasks.addLast(task)
            changed.signalAll()
        }
    }

    fun hasFailed(key: TileKey): Boolean = lock.withLock { key in failed }

    /** The view dropped what was read for this page, so it may be asked for again. */
    fun forget(page: Int) {
        lock.withLock { described.remove(page) }
    }

    /** Forget what was read or given up on, for example when the view is resized. */
    fun reset() {
        lock.withLock {
            failed.clear()
            described.clear()
        }
    }

    fun shutdown() {
        lock.withLock {
            stopped = true
            wanted = emptyList()
            tasks.clear()
            if (running is Job.Picture) document.cancelRender()
            changed.signalAll()
        }
    }

    override fun run() {
        while (!stopped) {
            var task: (() -> Unit)? = null
            var job: Job? = null
            lock.withLock {
                task = tasks.removeFirstOrNull()
                if (task == null) {
                    job = wanted.firstOrNull { needed(it) }
                    running = job
                    cancelled = false
                    if (job == null && !stopped) changed.await()
                }
            }
            try {
                task?.invoke()
                when (val next = job) {
                    is Job.Picture -> draw(next)
                    is Job.Details -> describe(next.page)
                    null -> {}
                }
            } catch (e: OutOfMemoryError) {
                pictures.evictAll()
                (job as? Job.Picture)?.let { lock.withLock { failed.add(it.key) } }
            } catch (e: RuntimeException) {
                Log.w("Folio", "Page work failed", e)
                lock.withLock {
                    (job as? Job.Picture)?.let { failed.add(it.key) }
                    (job as? Job.Details)?.let { described.add(it.page) }
                }
                onPicture()
            }
        }
    }

    private fun needed(job: Job): Boolean = when (job) {
        is Job.Picture -> job.key !in failed && pictures.get(job.key) == null
        is Job.Details -> job.page !in described
    }

    private fun draw(job: Job.Picture) {
        val bitmap = Bitmap.createBitmap(job.width, job.height, Bitmap.Config.ARGB_8888)
        val drawn = document.render(job.key.page, bitmap, job.left, job.top, job.pageWidth, job.pageHeight)
        val abandoned = lock.withLock {
            running = null
            if (!drawn && !cancelled) failed.add(job.key)
            !drawn
        }
        if (!abandoned) {
            bitmap.prepareToDraw()
            pictures.put(job.key, bitmap)
        }
        onPicture()
    }

    private fun describe(page: Int) {
        val details = PageDetails(document.textPage(page) ?: TextPage.EMPTY, document.links(page))
        lock.withLock { described.add(page) }
        onDetails(page, details)
    }
}
