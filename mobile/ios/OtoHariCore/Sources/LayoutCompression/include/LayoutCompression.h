#include <stddef.h>
#include <stdint.h>

// Returns zero for incomplete input, trailing bytes or insufficient output space.
size_t oh_layout_deflate(const uint8_t *input, size_t length, uint8_t *output, size_t capacity);
size_t oh_layout_inflate(const uint8_t *input, size_t length, uint8_t *output, size_t capacity);
