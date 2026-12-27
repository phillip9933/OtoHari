// Static surface maps for the native turntable. Build with C++17 and cairo.
// Coordinates share the player's 1000-unit deck. Only the label and arm move.
#include <algorithm>
#include <cairo.h>
#include <cmath>
#include <cstdint>
#include <initializer_list>
#include <random>

static double sat(double x) { return std::clamp(x, 0., 1.); }
static double g(double x) { return exp(-x * x); }
static uint32_t pixel(double r, double green, double blue, double a = 1.) {
    auto channel = [a](double v) { return uint32_t(sat(v / 255) * 255 * a + .5); };
    return (uint32_t(a * 255 + .5) << 24) | (channel(r) << 16) | (channel(green) << 8) | channel(blue);
}
template <typename Paint> void render(const char *name, int n, Paint paint) {
    auto surface = cairo_image_surface_create(CAIRO_FORMAT_ARGB32, n, n);
    auto pixels = (uint32_t *)cairo_image_surface_get_data(surface);
    std::minstd_rand random(345);
    for (int j = 0; j < n; j++)
        for (int i = 0; i < n; i++) {
            double x = (i + .5) * 1000 / n, y = (j + .5) * 1000 / n;
            pixels[j * n + i] = paint(x, y, (double(random()) / random.max() - .5));
        }
    cairo_surface_mark_dirty(surface);
    cairo_surface_write_to_png(surface, name);
    cairo_surface_destroy(surface);
}
static uint32_t vinyl(double x, double y, double noise) {
    x -= 418;
    y -= 515;
    double r = hypot(x, y), a = atan2(y, x);
    double beam = sin(a + .32 + .025 * cos(r * .042)), cold = cos(a - .32);
    double sun = .24 * g(beam / .58) + .35 * g(beam / .23) + .29 * g(beam / .095) + .12 * g(beam / .038);
    double blue = .63 * g(cold / .23) + .18 * g(cold / .61);
    double glint = .46 + .27 * cos(a + .8) + .24 * cos(3 * a - 1.6) + .2 * cos(6 * a + .6);
    if (r > 404)
        return pixel(0, 0, 0, .79 * g(std::max(0., hypot(x - 2, y - 19) - 394) / 21));
    if (r > 375) {
        double l = (r < 379 || (r > 389 && r < 391) || r > 402)
                       ? 15
                       : (45 + 175 * glint) * (.87 + .06 * sin(r * 3) + .6 * g((r - 393) / 1.8) +
                                               .32 * g((r - 381) / 1.3));
        return pixel(l * 1.04, l, l * .93);
    }
    if (r < 158) {
        double l = 18 + 40 * sun + 87 * g((r - 144) / 1.4) + 19 * g((r - 151) / .8);
        return pixel(l, l * .96, l * .91);
    }
    // Modulated groove pitch and variable-width lead-out and inter-track lands.
    double land = std::min({fabs(r - 196), fabs(r - 237), fabs(r - 296), fabs(r - 338), fabs(r - 369)});
    double t = r * 2.04 + sin(r * .26) + .22 * sin(r * 1.54);
    double texture =
        .09 * cos(.12 * r) + .067 * sin(r * .34) + .038 * cos(r * .94) + .034 * sin(r * 4.34);
    double grooves = (land < 2 || r < 174)
                         ? .33 + .4 * g((land - .7) / .5)
                         : .87 + .17 * sin(t) + .065 * sin(2 * t) + texture + .06 * noise;
    double hot = (12 + sun * (86 + 26 * cos(a)) + 32 * blue) * grooves;
    double base = 6 + noise * 3 + 14 * g((r - 373) / 1.4);
    return pixel(base + hot * (1 + .09 * sun), base + hot, base + hot * (1 + .21 * blue - .15 * sun));
}
static void button(const char *file, double red, double green, double blue) {
    render(file, 256, [=](double x, double y, double noise) {
        x -= 500;
        y -= 500;
        double r = hypot(x, y), a = atan2(y, x);
        double beam = sin(a + .24);
        double light = .84 + .2 * g(beam / .4) + .12 * g(beam / .15) + .10 * g(cos(a + .7) / .38) +
                       .025 * cos(r * 1.35) + .018 * cos(r * .42) + .04 * noise - .05 * y / 500;
        if (r > 477)
            return pixel(0, 0, 0, .9 * sat((500 - r) / 23));
        if (r > 450)
            return pixel(16, 15, 14);
        if (r > 420)
            light = .51 - .38 * sin(a + .65) + .3 * g((r - 446) / 5);
        else
            light += .07 * g((r - 416) / 6);
        return pixel(red * light, green * light, blue * light);
    });
}

static cairo_t *c;
static void solid(int rgb, double alpha = 1) {
    cairo_set_source_rgba(c, (rgb >> 16) / 255., ((rgb >> 8) & 255) / 255., (rgb & 255) / 255., alpha);
}
static void metal(double x, double w, std::initializer_list<int> colors) {
    auto p = cairo_pattern_create_linear(x, 0, x + w, 0);
    int i = 0;
    for (int v : colors)
        cairo_pattern_add_color_stop_rgb(p, double(i++) / (colors.size() - 1), (v >> 16) / 255.,
                                         ((v >> 8) & 255) / 255., (v & 255) / 255.);
    cairo_set_source(c, p);
    cairo_pattern_destroy(p);
}
static void circle(double x, double y, double r) {
    cairo_arc(c, x, y, r, 0, 2 * M_PI);
    cairo_fill(c);
}
static void box(double x, double y, double w, double h, double r = 1) {
    cairo_new_sub_path(c);
    cairo_arc(c, x + w - r, y + r, r, -M_PI / 2, 0);
    cairo_arc(c, x + w - r, y + h - r, r, 0, M_PI / 2);
    cairo_arc(c, x + r, y + h - r, r, M_PI / 2, M_PI);
    cairo_arc(c, x + r, y + r, r, M_PI, 3 * M_PI / 2);
    cairo_close_path(c);
    cairo_fill(c);
}
static void arm() {
    auto surface = cairo_image_surface_create(CAIRO_FORMAT_ARGB32, 400, 1600);
    c = cairo_create(surface);
    cairo_scale(c, 2, 2);
    cairo_translate(c, 100, 166);
    const auto chrome = {0x302c29, 0xbab5aa, 0xfff8df, 0xd8cdb8, 0xa69d91,
                         0x686460, 0x373630, 0xc4beb3, 0x47423c};
    const auto brass = {0x473423, 0xedc984, 0xffe7ba, 0xad814b, 0x463724};
    for (int i = 12; i >= 1; i--) {
        solid(0x090602, .082);
        circle(4, 12, 78 + i);
        box(-29 - i, -117 - i, 70 + 2 * i, 104 + 2 * i, 7);
        box(5 - i, 0, 23 + 2 * i, 530, 11);
        box(-22 - i, 496, 62 + 2 * i, 93 + 2 * i, 8);
    }
    solid(0x171615);
    circle(0, 0, 78);
    metal(-74, 148, chrome);
    circle(0, 0, 74);
    solid(0x1a1917);
    circle(0, 0, 69);
    solid(0x393937);
    circle(0, 0, 63);
    solid(0x151312);
    circle(0, 0, 58);
    for (int i = 0; i < 4; i++) {
        cairo_rotate(c, M_PI / 2);
        metal(-6, 12, chrome);
        circle(0, 64, 5);
        solid(0x1b1917);
        box(-3, 63, 6, 2);
    }
    metal(-12, 24, chrome);
    box(-12, -127, 24, 625, 6);
    metal(-34, 68, chrome);
    box(-34, -122, 68, 64, 6);
    for (int i = 0; i < 12; i++) {
        solid(0x191714, .6);
        box(-34, -116 + i * 4, 68, 1.5);
    }
    metal(-38, 76, brass);
    box(-38, -68, 76, 7, 3);
    metal(-46, 92, chrome);
    circle(0, 0, 46);
    solid(0x242323);
    circle(0, 0, 40);
    metal(-28, 56, brass);
    circle(0, 0, 27);
    solid(0x211d19);
    circle(0, 0, 19);
    metal(-13, 26, chrome);
    circle(0, 0, 13);
    solid(0x29251f);
    box(-8, -2, 16, 4);
    metal(-19, 38, chrome);
    box(-19, 444, 38, 34, 3);
    for (int i = 0; i < 12; i++) {
        solid(0x201912, .35);
        box(-18 + 3 * i, 447, 1, 28);
    }
    metal(-18, 36, brass);
    box(-18, 479, 36, 7);
    cairo_translate(c, 0, 554);
    cairo_rotate(c, .21);
    solid(0x1b1712);
    box(-22, -27, 44, 68, 5);
    metal(-22, 44, brass);
    box(-22, 27, 44, 10);
    solid(0x982e1c);
    box(-18, 36, 36, 7, 2);
    solid(0x171717);
    box(24, -6, 50, 10, 4);
    metal(24, 50, chrome);
    box(24, -8, 50, 8, 4);
    solid(0x28221b);
    box(-31, -58, 62, 88, 8);
    metal(-30, 60, {0x95794f, 0xceaf7d, 0xefdbb4, 0xe3ca9e, 0xbaa179, 0x6e5940});
    box(-30, -61, 60, 87, 8);
    for (int x : {-14, 0, 14}) {
        solid(0xf7dbab);
        box(x - 4, -48, 9, 39, 4);
        solid(0x34291c);
        box(x - 4, -50, 9, 39, 4);
    }
    for (int x : {-16, 16}) {
        solid(0x694c32);
        circle(x, 9, 8);
        metal(x - 7, 14, chrome);
        circle(x, 7, 7);
        solid(0x453a30);
        box(x - 5, 6, 10, 2);
    }
    cairo_destroy(c);
    cairo_surface_write_to_png(surface, "skin_arm.png");
    cairo_surface_destroy(surface);
}
int main() {
    render("skin_platter.png", 1000, vinyl);
    button("skin_silver.png", 218, 215, 206);
    button("skin_graphite.png", 63, 65, 69);
    button("skin_gold.png", 233, 195, 135);
    arm();
}
