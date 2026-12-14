cmake_minimum_required(VERSION 3.22.1)
project(folio C)

# Prebuilt PDFium, unpacked by the fetchPdfium Gradle task.
set(PDFIUM_ROOT "" CACHE PATH "Directory holding one PDFium package per ABI")
set(PDFIUM_ABI "${PDFIUM_ROOT}/${ANDROID_ABI}")

add_library(pdfium SHARED IMPORTED)
set_target_properties(pdfium PROPERTIES IMPORTED_LOCATION "${PDFIUM_ABI}/lib/libpdfium.so")

add_library(folio SHARED folio_core.c folio_jni.c)
target_include_directories(folio PRIVATE "${PDFIUM_ABI}/include")
target_compile_options(folio PRIVATE -Wall -Wextra -Werror=implicit-function-declaration -fvisibility=hidden)
target_link_libraries(folio PRIVATE pdfium jnigraphics)
# Required for devices with 16 KB memory pages.
target_link_options(folio PRIVATE -Wl,-z,max-page-size=16384)
