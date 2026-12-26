#define _GNU_SOURCE

#include "folio_core.h"

#include <errno.h>
#include <limits.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include "fpdf_annot.h"
#include "fpdf_doc.h"
#include "fpdf_edit.h"
#include "fpdf_flatten.h"
#include "fpdf_formfill.h"
#include "fpdf_ppo.h"
#include "fpdf_progressive.h"
#include "fpdf_save.h"
#include "fpdf_text.h"
#include "fpdfview.h"

#define PAGE_CACHE_SIZE 4
#define MAX_TEXT_CHARS 1000000
#define MAX_LINKS_PER_PAGE 1000
#define MAX_OUTLINE_ITEMS 5000
#define MAX_OUTLINE_DEPTH 24
#define OUTLINE_SET_SIZE 16384 /* power of two, over three times the item cap */
#define MAX_URI_BYTES 4096
#define DEVICE_SCALE 100

typedef struct {
    int index;
    FPDF_PAGE page;
    unsigned long used;
} cached_page;

struct folio_doc {
    FPDF_DOCUMENT doc;
    FPDF_FORMHANDLE form;
    FPDF_FORMFILLINFO form_info;
    FPDF_FILEACCESS access;
    int fd;
    cached_page pages[PAGE_CACHE_SIZE];
    unsigned long clock;
    atomic_int cancel_generation;
    int render_generation;
};

/* ---- file access ------------------------------------------------------- */

static int read_at(int fd, unsigned long position, unsigned char *buffer, unsigned long size) {
    while (size > 0) {
        ssize_t n = pread64(fd, buffer, size, (off64_t)position);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return 0;
        buffer += n;
        position += (unsigned long)n;
        size -= (unsigned long)n;
    }
    return 1;
}

static int doc_get_block(void *param, unsigned long position, unsigned char *buffer,
                         unsigned long size) {
    return read_at(((folio_doc *)param)->fd, position, buffer, size);
}

static int fd_get_block(void *param, unsigned long position, unsigned char *buffer,
                        unsigned long size) {
    return read_at(*(const int *)param, position, buffer, size);
}

typedef struct {
    FPDF_FILEWRITE base;
    int fd;
    int failed;
} fd_writer;

static int write_block(FPDF_FILEWRITE *self, const void *data, unsigned long size) {
    fd_writer *writer = (fd_writer *)self;
    const unsigned char *p = data;
    while (size > 0) {
        ssize_t n = write(writer->fd, p, size);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) {
            writer->failed = 1;
            return 0;
        }
        p += n;
        size -= (unsigned long)n;
    }
    return 1;
}

static int save_with(FPDF_DOCUMENT doc, int fd, FPDF_DWORD flags) {
    fd_writer writer;
    writer.base.version = 1;
    writer.base.WriteBlock = write_block;
    writer.fd = fd;
    writer.failed = 0;
    FPDF_BOOL ok = FPDF_SaveAsCopy(doc, &writer.base, flags);
    return ok && !writer.failed ? FOLIO_OK : FOLIO_ERR_IO;
}

static int save_to(FPDF_DOCUMENT doc, int fd) { return save_with(doc, fd, FPDF_NO_INCREMENTAL); }

/* ---- form environment --------------------------------------------------- */

/* Forms are only displayed, never edited, so every callback does nothing. */
static void ffi_invalidate(FPDF_FORMFILLINFO *self, FPDF_PAGE page, double l, double t, double r,
                           double b) {
    (void)self; (void)page; (void)l; (void)t; (void)r; (void)b;
}
static void ffi_set_cursor(FPDF_FORMFILLINFO *self, int type) { (void)self; (void)type; }
static int ffi_set_timer(FPDF_FORMFILLINFO *self, int elapse, TimerCallback callback) {
    (void)self; (void)elapse; (void)callback;
    return 0;
}
static void ffi_kill_timer(FPDF_FORMFILLINFO *self, int id) { (void)self; (void)id; }
static FPDF_SYSTEMTIME ffi_local_time(FPDF_FORMFILLINFO *self) {
    (void)self;
    FPDF_SYSTEMTIME time;
    memset(&time, 0, sizeof(time));
    return time;
}
static void ffi_on_change(FPDF_FORMFILLINFO *self) { (void)self; }
static FPDF_PAGE ffi_get_page(FPDF_FORMFILLINFO *self, FPDF_DOCUMENT doc, int index) {
    (void)self; (void)doc; (void)index;
    return NULL;
}
static FPDF_PAGE ffi_current_page(FPDF_FORMFILLINFO *self, FPDF_DOCUMENT doc) {
    (void)self; (void)doc;
    return NULL;
}
static int ffi_rotation(FPDF_FORMFILLINFO *self, FPDF_PAGE page) {
    (void)self; (void)page;
    return 0;
}
static void ffi_named_action(FPDF_FORMFILLINFO *self, FPDF_BYTESTRING action) {
    (void)self; (void)action;
}
static void ffi_text_focus(FPDF_FORMFILLINFO *self, FPDF_WIDESTRING value, FPDF_DWORD length,
                           FPDF_BOOL focus) {
    (void)self; (void)value; (void)length; (void)focus;
}
static void ffi_uri_action(FPDF_FORMFILLINFO *self, FPDF_BYTESTRING uri) { (void)self; (void)uri; }
static void ffi_goto_action(FPDF_FORMFILLINFO *self, int page, int zoom, float *position,
                            int count) {
    (void)self; (void)page; (void)zoom; (void)position; (void)count;
}

static void init_form(folio_doc *d) {
    FPDF_FORMFILLINFO *info = &d->form_info;
    info->version = 1;
    info->FFI_Invalidate = ffi_invalidate;
    info->FFI_OutputSelectedRect = ffi_invalidate;
    info->FFI_SetCursor = ffi_set_cursor;
    info->FFI_SetTimer = ffi_set_timer;
    info->FFI_KillTimer = ffi_kill_timer;
    info->FFI_GetLocalTime = ffi_local_time;
    info->FFI_OnChange = ffi_on_change;
    info->FFI_GetPage = ffi_get_page;
    info->FFI_GetCurrentPage = ffi_current_page;
    info->FFI_GetRotation = ffi_rotation;
    info->FFI_ExecuteNamedAction = ffi_named_action;
    info->FFI_SetTextFieldFocus = ffi_text_focus;
    info->FFI_DoURIAction = ffi_uri_action;
    info->FFI_DoGoToAction = ffi_goto_action;
    d->form = FPDFDOC_InitFormFillEnvironment(d->doc, info);
}

/* ---- page cache --------------------------------------------------------- */

static void close_slot(folio_doc *d, cached_page *slot) {
    if (!slot->page) return;
    if (d->form) FORM_OnBeforeClosePage(slot->page, d->form);
    FPDF_ClosePage(slot->page);
    slot->page = NULL;
}

static void release_pages(folio_doc *d) {
    for (int i = 0; i < PAGE_CACHE_SIZE; i++) close_slot(d, &d->pages[i]);
}

static FPDF_PAGE get_page(folio_doc *d, int index) {
    if (index < 0 || index >= FPDF_GetPageCount(d->doc)) return NULL;
    cached_page *victim = &d->pages[0];
    for (int i = 0; i < PAGE_CACHE_SIZE; i++) {
        cached_page *slot = &d->pages[i];
        if (slot->page && slot->index == index) {
            slot->used = ++d->clock;
            return slot->page;
        }
        if (victim->page && (!slot->page || slot->used < victim->used)) victim = slot;
    }
    close_slot(d, victim);
    FPDF_PAGE page = FPDF_LoadPage(d->doc, index);
    if (!page) return NULL;
    if (d->form) FORM_OnAfterLoadPage(page, d->form);
    victim->page = page;
    victim->index = index;
    victim->used = ++d->clock;
    return page;
}

/* ---- lifecycle ---------------------------------------------------------- */

void folio_init(const char **font_paths) {
    static int initialised = 0;
    if (initialised) return;
    FPDF_LIBRARY_CONFIG config;
    memset(&config, 0, sizeof(config));
    config.version = 2;
    config.m_pUserFontPaths = font_paths;
    FPDF_InitLibraryWithConfig(&config);
    initialised = 1;
}

folio_doc *folio_open(int fd, const char *password, int *error) {
    struct stat info;
    if (fd < 0 || fstat(fd, &info) != 0 || info.st_size <= 0) {
        *error = FOLIO_ERR_FILE;
        if (fd >= 0) close(fd);
        return NULL;
    }
    folio_doc *d = calloc(1, sizeof(*d));
    if (!d || (unsigned long long)info.st_size > (unsigned long long)ULONG_MAX) {
        *error = FOLIO_ERR_MEMORY;
        free(d);
        close(fd);
        return NULL;
    }
    d->fd = fd;
    d->access.m_FileLen = (unsigned long)info.st_size;
    d->access.m_GetBlock = doc_get_block;
    d->access.m_Param = d;
    d->doc = FPDF_LoadCustomDocument(&d->access, password);
    if (!d->doc) {
        unsigned long code = FPDF_GetLastError();
        *error = code == 0 ? FOLIO_ERR_FORMAT : (int)code;
        folio_close(d);
        return NULL;
    }
    if (FPDF_GetPageCount(d->doc) <= 0) {
        *error = FOLIO_ERR_FORMAT;
        folio_close(d);
        return NULL;
    }
    if (FPDF_GetFormType(d->doc) != FORMTYPE_NONE) init_form(d);
    *error = FOLIO_OK;
    return d;
}

folio_doc *folio_new_document(void) {
    folio_doc *d = calloc(1, sizeof(*d));
    if (!d) return NULL;
    d->fd = -1;
    d->doc = FPDF_CreateNewDocument();
    if (!d->doc) {
        free(d);
        return NULL;
    }
    return d;
}

void folio_close(folio_doc *d) {
    if (!d) return;
    if (d->doc) {
        release_pages(d);
        if (d->form) FPDFDOC_ExitFormFillEnvironment(d->form);
        FPDF_CloseDocument(d->doc);
    }
    if (d->fd >= 0) close(d->fd);
    free(d);
}

void folio_cancel(folio_doc *d) { atomic_fetch_add(&d->cancel_generation, 1); }

/* ---- pages -------------------------------------------------------------- */

int folio_page_count(folio_doc *d) { return FPDF_GetPageCount(d->doc); }

void folio_page_size(folio_doc *d, int page, float *width, float *height) {
    FS_SIZEF size = {0, 0};
    /* Damaged pages report nothing useful: fall back to US Letter. */
    if (!FPDF_GetPageSizeByIndexF(d->doc, page, &size) || !(size.width >= 1) ||
        !(size.height >= 1) || size.width > 100000 || size.height > 100000) {
        size.width = 612;
        size.height = 792;
    }
    *width = size.width;
    *height = size.height;
}

static FPDF_BOOL need_pause(IFSDK_PAUSE *pause) {
    folio_doc *d = pause->user;
    return atomic_load(&d->cancel_generation) != d->render_generation;
}

int folio_render(folio_doc *d, int index, void *pixels, int width, int height, int stride,
                 int start_x, int start_y, int size_x, int size_y, int annotations) {
    if (width <= 0 || height <= 0 || size_x <= 0 || size_y <= 0) return FOLIO_ERR_UNKNOWN;
    d->render_generation = atomic_load(&d->cancel_generation);
    FPDF_PAGE page = get_page(d, index);
    if (!page) return FOLIO_ERR_PAGE;
    FPDF_BITMAP bitmap = FPDFBitmap_CreateEx(width, height, FPDFBitmap_BGRA, pixels, stride);
    if (!bitmap) return FOLIO_ERR_MEMORY;
    FPDFBitmap_FillRect(bitmap, 0, 0, width, height, 0xFFFFFFFF);
    /* Android's ARGB_8888 is laid out as RGBA in memory. */
    int flags = FPDF_REVERSE_BYTE_ORDER | (annotations ? FPDF_ANNOT : 0);
    IFSDK_PAUSE pause;
    pause.version = 1;
    pause.NeedToPauseNow = need_pause;
    pause.user = d;
    int status = FPDF_RenderPageBitmap_Start(bitmap, page, start_x, start_y, size_x, size_y, 0,
                                             flags, &pause);
    while (status == FPDF_RENDER_TOBECONTINUED && !need_pause(&pause)) {
        status = FPDF_RenderPage_Continue(page, &pause);
    }
    FPDF_RenderPage_Close(page);
    int cancelled = status == FPDF_RENDER_TOBECONTINUED;
    if (!cancelled && d->form && annotations) {
        FPDF_FFLDraw(d->form, bitmap, page, start_x, start_y, size_x, size_y, 0, flags);
    }
    FPDFBitmap_Destroy(bitmap);
    if (cancelled) return FOLIO_ERR_CANCELLED;
    return status == FPDF_RENDER_FAILED ? FOLIO_ERR_PAGE : FOLIO_OK;
}

/* ---- text --------------------------------------------------------------- */

static void device_size(FPDF_PAGE page, int *width, int *height) {
    float w = FPDF_GetPageWidthF(page);
    float h = FPDF_GetPageHeightF(page);
    if (!(w >= 1) || w > 100000) w = 612;
    if (!(h >= 1) || h > 100000) h = 792;
    *width = (int)(w * DEVICE_SCALE + 0.5f);
    *height = (int)(h * DEVICE_SCALE + 0.5f);
}

/* Converts a rectangle in PDF user space to top-left based page points. */
static void device_rect(FPDF_PAGE page, int width, int height, double left, double top,
                        double right, double bottom, float box[4]) {
    int ax = 0, ay = 0, bx = 0, by = 0;
    FPDF_PageToDevice(page, 0, 0, width, height, 0, left, top, &ax, &ay);
    FPDF_PageToDevice(page, 0, 0, width, height, 0, right, bottom, &bx, &by);
    box[0] = (float)(ax < bx ? ax : bx) / DEVICE_SCALE;
    box[1] = (float)(ay < by ? ay : by) / DEVICE_SCALE;
    box[2] = (float)(ax < bx ? bx : ax) / DEVICE_SCALE;
    box[3] = (float)(ay < by ? by : ay) / DEVICE_SCALE;
}

void folio_free_text(folio_text *text) {
    free(text->chars);
    free(text->boxes);
    memset(text, 0, sizeof(*text));
}

int folio_load_text(folio_doc *d, int index, folio_text *out) {
    memset(out, 0, sizeof(*out));
    FPDF_PAGE page = get_page(d, index);
    if (!page) return FOLIO_ERR_PAGE;
    FPDF_TEXTPAGE text = FPDFText_LoadPage(page);
    if (!text) return FOLIO_ERR_PAGE;
    int count = FPDFText_CountChars(text);
    if (count < 0) count = 0;
    if (count > MAX_TEXT_CHARS) count = MAX_TEXT_CHARS;
    /* Each character may need a surrogate pair. */
    out->chars = malloc(sizeof(uint16_t) * ((size_t)count * 2 + 1));
    out->boxes = malloc(sizeof(float) * 4 * ((size_t)count * 2 + 1));
    if (!out->chars || !out->boxes) {
        folio_free_text(out);
        FPDFText_ClosePage(text);
        return FOLIO_ERR_MEMORY;
    }
    int width, height;
    device_size(page, &width, &height);
    int n = 0;
    for (int i = 0; i < count; i++) {
        unsigned int c = FPDFText_GetUnicode(text, i);
        if (c == '\r') continue;
        if (c == 0 || c > 0x10FFFF) c = 0xFFFD;
        float box[4] = {0, 0, 0, 0};
        FS_RECTF r;
        if (FPDFText_GetLooseCharBox(text, i, &r)) {
            device_rect(page, width, height, r.left, r.top, r.right, r.bottom, box);
        }
        if (c >= 0x10000) {
            c -= 0x10000;
            out->chars[n] = (uint16_t)(0xD800 + (c >> 10));
            memcpy(&out->boxes[n * 4], box, sizeof(box));
            n++;
            c = 0xDC00 + (c & 0x3FF);
        }
        out->chars[n] = (uint16_t)c;
        memcpy(&out->boxes[n * 4], box, sizeof(box));
        n++;
    }
    out->length = n;
    FPDFText_ClosePage(text);
    return FOLIO_OK;
}

/* ---- links -------------------------------------------------------------- */

static int grow(void **items, int *capacity, int needed, size_t size) {
    if (needed <= *capacity) return 1;
    int next = *capacity ? *capacity * 2 : 16;
    while (next < needed) next *= 2;
    void *resized = realloc(*items, (size_t)next * size);
    if (!resized) return 0;
    *items = resized;
    *capacity = next;
    return 1;
}

static char *utf16_to_utf8(const unsigned short *in, int length) {
    char *out = malloc((size_t)length * 3 + 1);
    if (!out) return NULL;
    int n = 0;
    for (int i = 0; i < length && in[i]; i++) {
        uint32_t c = in[i];
        if (c >= 0xD800 && c < 0xDC00 && i + 1 < length && in[i + 1] >= 0xDC00 &&
            in[i + 1] < 0xE000) {
            c = 0x10000 + ((c - 0xD800) << 10) + (in[++i] - 0xDC00);
        }
        if (c < 0x80) {
            out[n++] = (char)c;
        } else if (c < 0x800) {
            out[n++] = (char)(0xC0 | (c >> 6));
            out[n++] = (char)(0x80 | (c & 0x3F));
        } else if (c < 0x10000) {
            out[n++] = (char)(0xE0 | (c >> 12));
            out[n++] = (char)(0x80 | ((c >> 6) & 0x3F));
            out[n++] = (char)(0x80 | (c & 0x3F));
        } else {
            out[n++] = (char)(0xF0 | (c >> 18));
            out[n++] = (char)(0x80 | ((c >> 12) & 0x3F));
            out[n++] = (char)(0x80 | ((c >> 6) & 0x3F));
            out[n++] = (char)(0x80 | (c & 0x3F));
        }
    }
    out[n] = 0;
    return out;
}

/* Where a destination points, as a fraction of the page height from the top. */
static float dest_fraction(folio_doc *d, int page, FPDF_DEST dest) {
    FPDF_BOOL has_x, has_y, has_zoom;
    FS_FLOAT x, y, zoom;
    if (!FPDFDest_GetLocationInPage(dest, &has_x, &has_y, &has_zoom, &x, &y, &zoom) || !has_y) {
        return -1;
    }
    float width, height;
    folio_page_size(d, page, &width, &height);
    float fraction = 1.0f - y / height;
    if (!(fraction >= 0)) return 0;
    return fraction > 1 ? 1 : fraction;
}

/* Follows internal destinations and web addresses; launch and remote actions are ignored. */
static void resolve_target(folio_doc *d, FPDF_DEST dest, FPDF_ACTION action, int *page,
                           float *y, char **uri) {
    *page = -1;
    *y = -1;
    *uri = NULL;
    if (!dest && action) {
        unsigned long type = FPDFAction_GetType(action);
        if (type == PDFACTION_GOTO) {
            dest = FPDFAction_GetDest(d->doc, action);
        } else if (type == PDFACTION_URI) {
            unsigned long length = FPDFAction_GetURIPath(d->doc, action, NULL, 0);
            if (length > 1 && length < MAX_URI_BYTES) {
                char *buffer = calloc(1, length + 1);
                if (buffer) {
                    FPDFAction_GetURIPath(d->doc, action, buffer, length);
                    *uri = buffer;
                }
            }
        }
    }
    if (dest) {
        int index = FPDFDest_GetDestPageIndex(d->doc, dest);
        if (index >= 0 && index < FPDF_GetPageCount(d->doc)) {
            *page = index;
            *y = dest_fraction(d, index, dest);
        }
    }
}

void folio_free_links(folio_link *links, int count) {
    for (int i = 0; i < count; i++) free(links[i].uri);
    free(links);
}

static int overlaps(const folio_link *links, int count, const float box[4]) {
    for (int i = 0; i < count; i++) {
        if (box[0] < links[i].right && box[2] > links[i].left && box[1] < links[i].bottom &&
            box[3] > links[i].top) {
            return 1;
        }
    }
    return 0;
}

int folio_load_links(folio_doc *d, int index, folio_link **out, int *count) {
    *out = NULL;
    *count = 0;
    FPDF_PAGE page = get_page(d, index);
    if (!page) return FOLIO_ERR_PAGE;
    int width, height;
    device_size(page, &width, &height);
    folio_link *items = NULL;
    int n = 0, capacity = 0;

    int position = 0;
    FPDF_LINK link;
    while (n < MAX_LINKS_PER_PAGE && FPDFLink_Enumerate(page, &position, &link)) {
        FS_RECTF r;
        if (!FPDFLink_GetAnnotRect(link, &r)) continue;
        int dest_page;
        float dest_y;
        char *uri;
        resolve_target(d, FPDFLink_GetDest(d->doc, link), FPDFLink_GetAction(link), &dest_page,
                       &dest_y, &uri);
        if (dest_page < 0 && !uri) continue;
        if (!grow((void **)&items, &capacity, n + 1, sizeof(*items))) {
            free(uri);
            break;
        }
        float box[4];
        device_rect(page, width, height, r.left, r.top, r.right, r.bottom, box);
        folio_link item = {box[0], box[1], box[2], box[3], dest_page, dest_y, uri};
        items[n++] = item;
    }

    /* Web addresses written as plain text, without a link annotation. */
    int annotated = n;
    FPDF_TEXTPAGE text = FPDFText_LoadPage(page);
    FPDF_PAGELINK web = text ? FPDFLink_LoadWebLinks(text) : NULL;
    int total = web ? FPDFLink_CountWebLinks(web) : 0;
    for (int i = 0; i < total && n < MAX_LINKS_PER_PAGE; i++) {
        int units = FPDFLink_GetURL(web, i, NULL, 0);
        if (units <= 1 || units > MAX_URI_BYTES) continue;
        unsigned short *wide = malloc(sizeof(unsigned short) * (size_t)units);
        if (!wide) break;
        FPDFLink_GetURL(web, i, wide, units);
        char *uri = utf16_to_utf8(wide, units - 1);
        free(wide);
        if (!uri) break;
        int rects = FPDFLink_CountRects(web, i);
        for (int j = 0; j < rects && n < MAX_LINKS_PER_PAGE; j++) {
            double l, t, r, b;
            if (!FPDFLink_GetRect(web, i, j, &l, &t, &r, &b)) continue;
            float box[4];
            device_rect(page, width, height, l, t, r, b, box);
            if (overlaps(items, annotated, box)) continue;
            char *copy = strdup(uri);
            if (!copy || !grow((void **)&items, &capacity, n + 1, sizeof(*items))) {
                free(copy);
                break;
            }
            folio_link item = {box[0], box[1], box[2], box[3], -1, -1, copy};
            items[n++] = item;
        }
        free(uri);
    }
    if (web) FPDFLink_CloseWebLinks(web);
    if (text) FPDFText_ClosePage(text);

    *out = items;
    *count = n;
    return FOLIO_OK;
}

/* ---- outline ------------------------------------------------------------ */

typedef struct {
    folio_outline_item *items;
    int count;
    int capacity;
    FPDF_BOOKMARK *seen; /* hash set: damaged files can link bookmarks in circles */
} outline_builder;

static int visit(outline_builder *builder, FPDF_BOOKMARK mark) {
    size_t i = ((uintptr_t)mark >> 4) & (OUTLINE_SET_SIZE - 1);
    while (builder->seen[i]) {
        if (builder->seen[i] == mark) return 0;
        i = (i + 1) & (OUTLINE_SET_SIZE - 1);
    }
    builder->seen[i] = mark;
    return 1;
}

static void walk_outline(folio_doc *d, FPDF_BOOKMARK parent, int level, outline_builder *out) {
    for (FPDF_BOOKMARK mark = FPDFBookmark_GetFirstChild(d->doc, parent);
         mark && out->count < MAX_OUTLINE_ITEMS;
         mark = FPDFBookmark_GetNextSibling(d->doc, mark)) {
        if (!visit(out, mark)) return;
        if (!grow((void **)&out->items, &out->capacity, out->count + 1, sizeof(*out->items))) {
            return;
        }
        folio_outline_item item;
        memset(&item, 0, sizeof(item));
        item.level = level;
        unsigned long bytes = FPDFBookmark_GetTitle(mark, NULL, 0);
        if (bytes > 2 && bytes < 65536) {
            item.title = malloc(bytes);
            if (item.title) {
                FPDFBookmark_GetTitle(mark, item.title, bytes);
                item.title_length = (int)(bytes / 2) - 1;
                if (item.title_length > 512) item.title_length = 512;
            }
        }
        resolve_target(d, FPDFBookmark_GetDest(d->doc, mark), FPDFBookmark_GetAction(mark),
                       &item.dest_page, &item.dest_y, &item.uri);
        out->items[out->count++] = item;
        if (level + 1 < MAX_OUTLINE_DEPTH) walk_outline(d, mark, level + 1, out);
    }
}

void folio_free_outline(folio_outline_item *items, int count) {
    for (int i = 0; i < count; i++) {
        free(items[i].title);
        free(items[i].uri);
    }
    free(items);
}

int folio_load_outline(folio_doc *d, folio_outline_item **out, int *count) {
    outline_builder builder;
    memset(&builder, 0, sizeof(builder));
    builder.seen = calloc(OUTLINE_SET_SIZE, sizeof(*builder.seen));
    if (!builder.seen) return FOLIO_ERR_MEMORY;
    walk_outline(d, NULL, 0, &builder);
    free(builder.seen);
    *out = builder.items;
    *count = builder.count;
    return FOLIO_OK;
}

/* ---- information -------------------------------------------------------- */

int folio_meta(folio_doc *d, const char *tag, uint16_t *buffer, int capacity) {
    unsigned long bytes = FPDF_GetMetaText(d->doc, tag, NULL, 0);
    if (bytes <= 2 || bytes > 65536 || capacity <= 0) return 0;
    uint16_t *value = malloc(bytes);
    if (!value) return 0;
    FPDF_GetMetaText(d->doc, tag, value, bytes);
    int units = (int)(bytes / 2) - 1;
    if (units > capacity) units = capacity;
    memcpy(buffer, value, (size_t)units * 2);
    free(value);
    return units;
}

unsigned long folio_permissions(folio_doc *d) { return FPDF_GetDocPermissions(d->doc); }

int folio_security_revision(folio_doc *d) { return FPDF_GetSecurityHandlerRevision(d->doc); }

int folio_form_type(folio_doc *d) { return FPDF_GetFormType(d->doc); }

/* ---- tools -------------------------------------------------------------- */

/*
 * Imported pages do not bring the source form dictionary with them, so turn
 * filled fields into page content first. Changes only the in-memory copy.
 */
static void flatten_forms(folio_doc *d) {
    release_pages(d);
    int count = FPDF_GetPageCount(d->doc);
    for (int i = 0; i < count; i++) {
        if (d->form) {
            /* Loading through the form environment builds missing field appearances. */
            FPDF_PAGE prepared = FPDF_LoadPage(d->doc, i);
            if (!prepared) continue;
            FORM_OnAfterLoadPage(prepared, d->form);
            FORM_OnBeforeClosePage(prepared, d->form);
            FPDF_ClosePage(prepared);
        }
        FPDF_PAGE page = FPDF_LoadPage(d->doc, i);
        if (!page) continue;
        int annotations = FPDFPage_GetAnnotCount(page);
        int has_widget = 0;
        for (int a = 0; a < annotations && !has_widget; a++) {
            FPDF_ANNOTATION annotation = FPDFPage_GetAnnot(page, a);
            if (!annotation) continue;
            has_widget = FPDFAnnot_GetSubtype(annotation) == FPDF_ANNOT_WIDGET;
            FPDFPage_CloseAnnot(annotation);
        }
        if (has_widget) FPDFPage_Flatten(page, FLAT_NORMALDISPLAY);
        FPDF_ClosePage(page);
    }
}

int folio_merge(folio_doc **docs, int count, int out_fd) {
    FPDF_DOCUMENT out = FPDF_CreateNewDocument();
    if (!out) return FOLIO_ERR_MEMORY;
    int result = FOLIO_OK;
    for (int i = 0; i < count; i++) {
        folio_doc *d = docs[i];
        if (d->form) {
            flatten_forms(d);
        } else {
            release_pages(d);
        }
        if (!FPDF_ImportPagesByIndex(out, d->doc, NULL, 0, FPDF_GetPageCount(out))) {
            result = FOLIO_ERR_FORMAT;
            break;
        }
    }
    if (result == FOLIO_OK) result = save_to(out, out_fd);
    FPDF_CloseDocument(out);
    return result;
}

int folio_append(folio_doc *d, folio_doc *more, int out_fd) {
    release_pages(d);
    if (more->form) {
        flatten_forms(more);
    } else {
        release_pages(more);
    }
    if (!FPDF_ImportPagesByIndex(d->doc, more->doc, NULL, 0, FPDF_GetPageCount(d->doc))) {
        return FOLIO_ERR_FORMAT;
    }
    return save_with(d->doc, out_fd, FPDF_NO_INCREMENTAL | FPDF_REMOVE_SECURITY);
}

static int turn_page(FPDF_DOCUMENT doc, int index, int turns) {
    if ((turns & 3) == 0) return 1;
    FPDF_PAGE page = FPDF_LoadPage(doc, index);
    if (!page) return 0;
    FPDFPage_SetRotation(page, (FPDFPage_GetRotation(page) + turns) & 3);
    FPDF_ClosePage(page);
    return 1;
}

int folio_organize(folio_doc *d, const int *order, const int *turns, int count, int force_new,
                   int out_fd) {
    int total = FPDF_GetPageCount(d->doc);
    if (count <= 0 || total <= 0) return FOLIO_ERR_PAGE;
    unsigned char *seen = calloc((size_t)total, 1);
    if (!seen) return FOLIO_ERR_MEMORY;
    int permutation = count == total;
    int moved = 0;
    for (int i = 0; i < count; i++) {
        if (order[i] < 0 || order[i] >= total) {
            free(seen);
            return FOLIO_ERR_PAGE;
        }
        if (seen[order[i]]) permutation = 0;
        seen[order[i]] = 1;
        if (order[i] != i) moved = 1;
    }
    free(seen);
    release_pages(d);

    if (permutation && !force_new) {
        /* Every page is kept: edit in place so bookmarks and forms survive. */
        for (int i = 0; i < count; i++) {
            if (!turn_page(d->doc, order[i], turns[i])) return FOLIO_ERR_PAGE;
        }
        if (moved && !FPDF_MovePages(d->doc, order, (unsigned long)count, 0)) {
            return FOLIO_ERR_UNKNOWN;
        }
        return save_to(d->doc, out_fd);
    }

    /* Pages are being removed: build a new file so their content is really gone. */
    if (d->form) flatten_forms(d);
    FPDF_DOCUMENT out = FPDF_CreateNewDocument();
    if (!out) return FOLIO_ERR_MEMORY;
    int result = FOLIO_OK;
    if (!FPDF_ImportPagesByIndex(out, d->doc, order, (unsigned long)count, 0)) {
        result = FOLIO_ERR_FORMAT;
    }
    for (int i = 0; result == FOLIO_OK && i < count; i++) {
        if (!turn_page(out, i, turns[i])) result = FOLIO_ERR_PAGE;
    }
    if (result == FOLIO_OK) {
        FPDF_CopyViewerPreferences(out, d->doc);
        result = save_to(out, out_fd);
    }
    FPDF_CloseDocument(out);
    return result;
}

int folio_add_jpeg_page(folio_doc *d, int jpeg_fd, float page_width, float page_height,
                        const double matrix[6]) {
    struct stat info;
    if (fstat(jpeg_fd, &info) != 0 || info.st_size <= 0 ||
        (unsigned long long)info.st_size > (unsigned long long)ULONG_MAX) {
        return FOLIO_ERR_FILE;
    }
    unsigned char magic[2];
    /* PDFium embeds whatever it is given, so check for the JPEG marker here. */
    if (!read_at(jpeg_fd, 0, magic, 2) || magic[0] != 0xFF || magic[1] != 0xD8) {
        return FOLIO_ERR_FORMAT;
    }
    int fd = jpeg_fd;
    FPDF_FILEACCESS access;
    access.m_FileLen = (unsigned long)info.st_size;
    access.m_GetBlock = fd_get_block;
    access.m_Param = &fd;

    int index = FPDF_GetPageCount(d->doc);
    FPDF_PAGE page = FPDFPage_New(d->doc, index, page_width, page_height);
    if (!page) return FOLIO_ERR_MEMORY;
    int result = FOLIO_OK;
    FPDF_PAGEOBJECT image = FPDFPageObj_NewImageObj(d->doc);
    if (!image || !FPDFImageObj_LoadJpegFileInline(&page, 1, image, &access)) {
        if (image) FPDFPageObj_Destroy(image);
        result = FOLIO_ERR_FORMAT;
    } else {
        FPDFImageObj_SetMatrix(image, matrix[0], matrix[1], matrix[2], matrix[3], matrix[4],
                               matrix[5]);
        FPDFPage_InsertObject(page, image);
        if (!FPDFPage_GenerateContent(page)) result = FOLIO_ERR_UNKNOWN;
    }
    FPDF_ClosePage(page);
    if (result != FOLIO_OK) FPDFPage_Delete(d->doc, index);
    return result;
}

int folio_save(folio_doc *d, int out_fd) {
    release_pages(d);
    return save_to(d->doc, out_fd);
}

int folio_save_plain(folio_doc *d, int out_fd) {
    release_pages(d);
    return save_with(d->doc, out_fd, FPDF_NO_INCREMENTAL | FPDF_REMOVE_SECURITY);
}
