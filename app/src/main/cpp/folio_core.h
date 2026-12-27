/*
 * Folio's PDF core: a small, JNI-free layer over PDFium.
 *
 * PDFium is not thread safe. Callers must serialise every call below except
 * folio_cancel(), which may be called from any thread.
 */
#ifndef FOLIO_CORE_H
#define FOLIO_CORE_H

#include <stddef.h>
#include <stdint.h>

/* The first values match FPDF_ERR_*. */
enum {
    FOLIO_OK = 0,
    FOLIO_ERR_UNKNOWN = 1,
    FOLIO_ERR_FILE = 2,
    FOLIO_ERR_FORMAT = 3,
    FOLIO_ERR_PASSWORD = 4,
    FOLIO_ERR_SECURITY = 5,
    FOLIO_ERR_PAGE = 6,
    FOLIO_ERR_MEMORY = 7,
    FOLIO_ERR_IO = 8,
    FOLIO_ERR_CANCELLED = 9
};

typedef struct folio_doc folio_doc;

/* Boxes are in page points, origin top-left, page rotation applied. */
typedef struct {
    int length;       /* UTF-16 code units */
    uint16_t *chars;
    float *boxes;     /* left, top, right, bottom per code unit */
} folio_text;

typedef struct {
    float left, top, right, bottom;
    int dest_page;    /* -1 when the link is not internal */
    float dest_y;     /* fraction of the page height from the top, or -1 */
    char *uri;        /* NULL when the link is internal */
} folio_link;

typedef struct {
    int level;
    int dest_page;
    float dest_y;
    uint16_t *title;
    int title_length;
    char *uri;
} folio_outline_item;

void folio_init(const char **font_paths);

/* Takes ownership of fd, also on failure. */
folio_doc *folio_open(int fd, const char *password, int *error);
folio_doc *folio_new_document(void);
void folio_close(folio_doc *doc);
void folio_cancel(folio_doc *doc);

int folio_page_count(folio_doc *doc);
void folio_page_size(folio_doc *doc, int page, float *width, float *height);

/*
 * Renders the page, scaled to size_x by size_y, with its top-left corner at
 * (start_x, start_y) of an RGBA_8888 buffer of width by height pixels.
 */
int folio_render(folio_doc *doc, int page, void *pixels, int width, int height, int stride,
                 int start_x, int start_y, int size_x, int size_y, int annotations);

int folio_load_text(folio_doc *doc, int page, folio_text *out);
void folio_free_text(folio_text *text);

int folio_load_links(folio_doc *doc, int page, folio_link **out, int *count);
void folio_free_links(folio_link *links, int count);

int folio_load_outline(folio_doc *doc, folio_outline_item **out, int *count);
void folio_free_outline(folio_outline_item *items, int count);

/* Returns the number of UTF-16 units written (without the terminator). */
int folio_meta(folio_doc *doc, const char *tag, uint16_t *buffer, int capacity);
unsigned long folio_permissions(folio_doc *doc);
int folio_security_revision(folio_doc *doc);
int folio_form_type(folio_doc *doc);

int folio_merge(folio_doc **docs, int count, int out_fd);

/*
 * Adds the pages of more after those of doc and writes the result without any password. doc's own
 * bookmarks and forms survive. Both documents are changed in memory.
 */
int folio_append(folio_doc *doc, folio_doc *more, int out_fd);

/*
 * Writes the pages listed in order (original indices), each turned by
 * turns[i] quarter turns clockwise. force_new always builds a fresh document,
 * which also drops encryption.
 */
int folio_organize(folio_doc *doc, const int *order, const int *turns, int count,
                   int force_new, int out_fd);

/* matrix maps the unit square to page space: a b c d e f. */
int folio_add_jpeg_page(folio_doc *doc, int jpeg_fd, float page_width, float page_height,
                        const double matrix[6]);
int folio_save(folio_doc *doc, int out_fd);
/*
 * Writes the whole document without any password or restrictions, in the flat layout (a classic cross
 * reference table, no object streams) that the pdfkit package rewrites from.
 */
int folio_save_plain(folio_doc *doc, int out_fd);

#endif
