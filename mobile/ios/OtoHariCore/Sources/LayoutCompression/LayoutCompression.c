#include "LayoutCompression.h"
#include <zlib.h>

static size_t transform(const uint8_t *input, size_t length, uint8_t *output, size_t capacity, int compressing) {
    if (!input || !output || !length || length > 65536 || !capacity || capacity > 65537) return 0;
    z_stream stream = {0};
    // A negative window size selects raw DEFLATE, matching CompressionStream("deflate-raw").
    int status = compressing
        ? deflateInit2(&stream, Z_DEFAULT_COMPRESSION, Z_DEFLATED, -15, 8, Z_DEFAULT_STRATEGY)
        : inflateInit2(&stream, -15);
    if (status != Z_OK) return 0;
    stream.next_in = (Bytef *)input;
    stream.avail_in = (uInt)length;
    stream.next_out = output;
    stream.avail_out = (uInt)capacity;
    status = compressing ? deflate(&stream, Z_FINISH) : inflate(&stream, Z_FINISH);
    size_t count = status == Z_STREAM_END && stream.avail_in == 0 ? stream.total_out : 0;
    if (compressing) deflateEnd(&stream);
    else inflateEnd(&stream);
    return count;
}

size_t oh_layout_deflate(const uint8_t *input, size_t length, uint8_t *output, size_t capacity) {
    return transform(input, length, output, capacity, 1);
}

size_t oh_layout_inflate(const uint8_t *input, size_t length, uint8_t *output, size_t capacity) {
    return transform(input, length, output, capacity, 0);
}
