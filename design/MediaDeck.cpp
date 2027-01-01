// Regenerate with node decks.mjs in the native artwork directory.
// The 1000-unit coordinate system is also the native touch / winding geometry.
// Bake lighting and material grain once. The clients only transform the cover,
// two tape packs and their hubs. Stencils carry no controls or printed labels.
#include <algorithm>
#include <cairo.h>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <string>

namespace {
using std::max;
using std::min;
struct Color {
    double r, g, b;
    Color(double r, double g, double b) : r(r), g(g), b(b) {}
    Color(int rgb) : r((rgb >> 16) & 255), g((rgb >> 8) & 255), b(rgb & 255) {}
    Color operator*(double f) const { return {r * f, g * f, b * f}; }
    Color operator+(Color v) const { return {r + v.r, g + v.g, b + v.b}; }
};
double clamp(double v) {
    return std::clamp(v, 0., 1.);
}
double sq(double x) {
    return x * x;
}
double gauss(double x) {
    return exp(-x * x);
}
double step(double x) {
    x = clamp(x);
    return x * x * (3 - 2 * x);
}
Color mix(Color a, Color b, double t) {
    return a * (1 - clamp(t)) + b * clamp(t);
}
Color gray(double a) {
    return {a, a, a};
}
double grain(int x, int y) {
    uint32_t z = x * 0x27d4eb2du + y * 0x9e3779b1u;
    z ^= z >> 16;
    z *= 0x7feb352du;
    z ^= z >> 15;
    z *= 0x846ca68bu;
    z ^= z >> 16;
    return (z & 65535) / 32767.5 - 1;
}
double box(double x, double y, double w, double h, double r) {
    double u = fabs(x) - w + r, v = fabs(y) - h + r;
    return hypot(max(u, 0.), max(v, 0.)) + min(max(u, v), 0.) - r;
}
double bevel(double x, double y, double w, double h, double r) {
    double u = max(fabs(x) - w + r, 0.), v = max(fabs(y) - h + r, 0.);
    return -(copysign(u, x) * .48 + copysign(v, y) * .84) / max(.01, hypot(u, v));
}
Color steel(double a, double n = 0) {
    // Anisotropic glints from two strip lights on the machined axis.
    double v = 156 + 57 * cos(2 * a + .73) + 27 * cos(5 * a - .7) + 49 * gauss(sin(a + .18) * 7) + n * 5;
    return {v * 1.035, v, v * .941};
}

struct Pixel {
    Color c;
    double alpha = 1, paint = 0, shell = 0;
    void solid(Color v) {
        c = v;
        paint = shell = 0;
        alpha = 1;
    }
    void over(Color v, double a) {
        a = clamp(a);
        double sum = alpha + (1 - alpha) * a;
        if (sum > 0)
            c = mix(c, v, a / sum);
        alpha = sum;
    }
};
enum Model { Ivory, Blue, HiFi, Clear, Portable };
Color chassis(Model model, double x, double y, double n) {
    // Polished chamfers, a diffuse light from above, fine lateral mill marks.
    double e = x - 54 * sin(y * .003);
    double line = grain(0, int(y * 1.7)) * 2.3 + grain(int(x * .014), int(y * 2.3)) * 2;
    double window = .18 * gauss((e - 202) / 175) + .105 * gauss((e - 872) / 92) - .12 * gauss((e - 700) / 167);
    Color base = 0;
    switch (model) {
    case Ivory:
        base = 0xdecdae;
        break;
    case Blue:
        base = 0x365a7a;
        break;
    case HiFi:
        base = 0xbab8b1;
        break;
    case Clear:
        base = 0xe1d7be;
        break;
    case Portable:
        base = 0x292a2c;
        break;
    }
    double film = 1.015 + window - .12 * y / 1000 - .045 * cos(y * .009);
    Color c = base * film + gray((model == HiFi ? line * 1.65 : line * .45) + n * 3.8);
    if (model == Portable || model == Blue)
        c = c + gray(39 * gauss((e - 190) / 203) + 17 * gauss(y / 81) - 9 * gauss((x - 612) / 196));
    if (model == Portable) {
        // Edge-to-edge graphite body and closely spaced horizontal machining.
        // Keep the lid seam, key centre lines and spindle in legacy coordinates.
        double sheen = 22 * gauss((e - 213) / 248) + 33 * gauss(y / 195) +
                       7 * gauss((e - 839) / 120) - 6 * gauss((x - 590) / 194);
        double milling = 2.6 * cos(y * 1.55) + 2.4 * n + .63 * line;
        return Color(0x303235) * (1.08 - .21 * y / 1000) + gray(sheen + milling);
    }
    double d = box(x - 500, y - 500, 499, 499, 37);
    double a = bevel(x - 500, y - 500, 499, 499, 37);
    double l = step((d + 25) / 23);
    c = c * (1 - l * .38) + gray(l * (a * 82 + 17) + (99 + 65 * a) * gauss((d + 6) / 2.1));
    if (d > -3)
        c = gray(20 + 11 * a);
    return c;
}
void hardware(Pixel &p, double x, double y, double angle, double size = 1.) {
    x /= size;
    y /= size;
    double r = hypot(x, y);
    if (r > 15)
        return;
    double t = atan2(y, x);
    Color c = steel(t + angle);
    if (r > 12.7)
        c = mix(p.c, 0x090806, .76 * step((15 - r) * .65));
    else if (r > 10.1)
        c = gray(41 + 22 * sin(t + .5) + 29 * gauss((r - 12) / .38));
    else {
        c = c * (.85 - .29 * sin(t + .39) * r / 10) + gray(45 * gauss((r - 9) / .43));
        double u = fabs(x * cos(angle) - y * sin(angle)), v = fabs(x * sin(angle) + y * cos(angle));
        double d = max(min(u, v) - 2.05, max(u, v) - 6.6);
        if (d < 1.2)
            c = d > 0 ? Color(0xf4eddf) : d > -.66 ? Color(0x58534b) : Color(0x1c1b19);
    }
    p.solid(c);
}
void keyboard(Pixel &p, Model model, double x, double y, double n) {
    double u = x - 500, v = y - 893;
    if (y < 821)
        return;
    // Countersunk grille perforations. The rear bevel catches the light.
    double gx = fabs(u) - 412;
    if (fabs(gx) < 49 && fabs(v) < 67) {
        double i = round(v / 16), k = round(gx / 16);
        if (fabs(i) <= 3 && fabs(k) <= 2) {
            double a = gx - k * 16, b = v - i * 16, r = hypot(a, b);
            if (r < 6.8)
                p.solid(r < 4.6 ? Color(0x111111) : mix(0x121111, 0xfff7e7, (b + 4) / 11) * .84);
        }
        return;
    }
    int index = int(round(u / 230));
    if (abs(index) > 1)
        return;
    u -= index * 230;
    bool amber = index == 0, square = model == HiFi;
    double r = square ? 14. : 62.;
    double slot = box(u, v - 3, 103, 69, r);
    double depth = box(u, v - 9, 97, 60, r - 6);
    double d = box(u, v + 5, 94, 55, r - 10);
    double light = bevel(u, v + 5, 94, 55, r - 10);
    Color c = p.c;
    if (slot > 0) {
        if (slot > 12)
            return;
        double z = bevel(u, v - 3, 103, 69, r);
        double m = gauss(slot / 5);
        c = mix(c, z > 0 ? Color(0x151412) : Color(0xfff9ed), m * (.29 + fabs(z) * .51));
    } else if (depth > 0)
        c = gray(9 + 18 * gauss((slot + 3) / 1.1) + n * 1.5);
    else if (d > 0)
        c = (amber ? Color(0x712505) : Color(0x161516)) * (.61 + .29 * cos(.038 * u) + .20 * light) +
            gray(9 * gauss((d - 4) / 2) + n * 2);
    else {
        Color base = amber ? Color(0xf67929) : Color(0x353432);
        if (model == Portable)
            base = amber ? Color(0xf16519) : Color(0x232427);
        double k = (v + 5) / 55;
        c = base * (1 - .14 * k - .16 * sq(k) + .05 * cos(.025 * u)) +
            gray(38 * gauss((k + .68) / .35) + 13 * gauss((u + 32) / 38) + n * 4 - 9 * gauss((k - .58) / .21));
        // Polished top lip and a fine witness line along the skirt of each key.
        c = c + gray(34 * gauss((k + .85) / .052) + 17 * gauss((k - .83) / .046));
        if (model == Portable) {
            // Glazed keys, with a warm line on the return edge of the orange rocker.
            c = c + gray(34 * gauss((k + .96) / .39) + 13 * gauss((k - .95) / .23));
            if (amber) c = c + Color(31, -9, -2) * gauss((k - .58) / .35);
        }
        double edge = step((d + 10) / 10);
        c = c * (1 - edge * .34) +
            gray((41 + 73 * light) * edge + (29 + 55 * max(0., light)) * gauss((d + 2.4) / 1.38));
        if (square && fabs(v - 35) < 5) {
            double a = round(u / 17), b = hypot(u - 17 * a, v - 35);
            if (fabs(a) < 2 && b < 4.25)
                c = c * (b < 3 ? .56 : 1.3);
        }
    }
    p.solid(c);
}
Pixel cassette(Model m, double x, double y, double n) {
    double u = x - 500, v = y - 441;
    Pixel p{chassis(m, x, y, n), 1, .72};
    const double recess = box(u, v, 455, 328, 44);
    if (recess > 0) {
        double k = bevel(u, v, 455, 328, 44);
        p.c = p.c + gray(gauss((recess - 3) / 3.3) * (18 - 92 * k) - 24 * gauss((recess - 8) / 8));
        if (recess < 9)
            p.paint = 0;
        double line = fabs(y - 796);
        if (line < 5)
            p.solid(p.c * (1 - .94 * gauss((y - 795) / 2.6)) + gray(78 * gauss((y - 798.5) / 1.4)));
        keyboard(p, m, x, y, n);
        return p;
    }
    double d = box(u, v, 437, 306, 28), q = bevel(u, v, 437, 306, 28);
    double wellLight = gauss((x - 234) / 180);
    p.solid(gray(9 + 21 * gauss((recess + 5) / 2) + 13 * wellLight + 5 * gauss((d - 3) / 2)));
    if (d > 0)
        return p;
    double spec = gauss((u + .76 * v + 208) / 142);
    p.c = Color(0x272525) * (.90 + .47 * spec + .08 * cos(.016 * u) + .21 * wellLight) + gray(n * 5);
    if (d > -9)
        p.c = gray(26 + 19 * q + gauss((d + 5.5) / 2.4) * (53 + 40 * q) + 9 * spec);
    else
        p.shell = .69;
    double insert = box(u, y - 402, 394, 244, 19);
    // Molded ridges on the cassette shell and a recessed paper insert.
    double rib = fmod(fabs(u), 5);
    if (fabs(u) > 399 && fabs(u) < 426 && y > 206 && y < 659)
        p.c = p.c + gray(14 * gauss((rib - 1) / .8) - 8 * gauss((rib - 3) / .7));
    if (insert < 2) {
        Color paper = m == HiFi ? Color(0xe8e4d9) : m == Blue ? Color(0xf4e7c8) : Color(0xf1e1bc);
        p.solid(paper * (.965 + .055 * wellLight - .042 * u / 500) +
                gray(n * 4 + 1.6 * grain(int(x / 3), int(y / 4))));
        if (insert > -2.8)
            p.c = p.c * clamp(-insert * .27 + .28);
        if (y > 300 && y <= 331) {
            int i = int((y - 300) / 10.5);
            int stripes[][3] = {
                {0xe09b25, 0xd94b1a, 0x167976}, {0x183752, 0x327ba1, 0xe57122}, {0xa91c30, 0x514d4b, 0x262424}};
            p.c = Color(stripes[m][i]) + gray(5 * n);
        }
        if (y > 331 && y < 604) {
            double ribs = fmod(y, 9);
            p.c = Color(0x252323) +
                  gray(22 * gauss((ribs - 2) / 1.4) - 15 * gauss((ribs - 5) / 1.6) + n * 3 + spec * 9);
            double inner = box(u, y - 459, 357, 125, 124);
            if (inner < 5) {
                double az = bevel(u, y - 459, 357, 125, 124);
                p.c = inner > -3 ? gray(41 + 26 * az + (48 + 40 * az) * gauss((inner - 1.8) / 1.2))
                                 : Color(0x141211) + gray(16 * spec + 2 * n - 14 * gauss((inner + 10) / 10) +
                                                          6 * cos(.031 * x));
            }
            double lens = box(u, y - 450, 74, 55, 13);
            if (lens < 3) {
                if (lens > 0)
                    p.c = gray(50 - 32 * bevel(u, y - 450, 74, 55, 13));
                else {
                    double t = gauss((x + y - 918) / 38);
                    p.c = Color(0x2c2926) * (.65 + .63 * t) + gray(n * 3 + 24 * gauss((lens + 3) / 1.5));
                    if (fabs(y - 450) < 2 && fabs(u) < 53)
                        p.c = 0xab9a80;
                }
            }
            if (fabs(u) < 65 && y > 521 && y < 547) {
                int i = int(round(u / 12));
                if (fabs(u - 12 * i) < 1.5 && y < 522 + (i % 5 == 0 ? 24 : 12))
                    p.c = 0xbcac96;
            }
        }
        if (box(x - 182, y - 236, 63, 63, 6) < 0)
            p.c = 0x241f1d;
        if (y > 239 && y < 241 && x > 265 && x < 779)
            p.c = p.c * .78;
        if (box(x - 835, y - 212, 36, 29, 4) < 0)
            p.c = 0x252321;
    }
    if (y > 656) {
        double edge = max(fabs(u) - 268 - (y - 660) * .35, 660 - y);
        if (edge < 4) {
            if (edge > 0)
                p.solid(0x100e0e);
            else if (edge > -3)
                p.solid(0x77716b);
            else
                p.c = p.c + gray(8 + 3 * sin(y * .78));
            double r = min(hypot(fabs(u) - 214, y - 703) - 15, hypot(fabs(u) - 122, y - 703) - 10);
            if (r < 4)
                p.solid(r > 1   ? gray(39 + .53 * (y - 692))
                        : r > 0 ? Color(0x101011)
                                : gray(10 + .23 * (y - 700)));
        }
    }
    hardware(p, fabs(u) - 411, y - 158, .48);
    hardware(p, fabs(u) - 411, y - 719, -.23);
    hardware(p, u, y - 702, .2, 1.16);
    return p;
}

Color prism(double a, double r) {
    double k = a * 3 + sin(a * 4) + r * .041;
    double l = 158 + 68 * cos(a * 4 - .3) + 22 * sin(a * 11) + 22 * sin(r * 2);
    return gray(l) + Color(cos(k), cos(k + 2.09), cos(k + 4.18)) * (27 + 23 * sin(a * 7));
}
Pixel disc(Model m, double x, double y, double n) {
    bool dark = m == Portable;
    double u = x - 500, v = y - 443, r = hypot(u, v), a = atan2(v, u);
    Pixel p{chassis(m, x, y, n), 1, .73};
    // The portable lid cuts a chord across the top of the same 710-unit disc.
    double lip = dark ? 199 - y : -500;
    double seam = dark ? max(r - 355., lip - 5) : r - 355.;
    // A small fillet keeps the right and left bends continuous under the lid.
    auto joint = [](double u, double v) {
        double h = clamp(.5 + .5 * (u - v) / 23);
        return u * h + v * (1 - h) + 23 * h * (1 - h);
    };
    if (dark)
        seam = joint(r - 355., lip - 5);
    double lens = joint(r - 344., lip);
    if (seam >= 10) {
        double gap = abs(y - (819 - u * u * .0005));
        if (y < 822 && gap < 7) {
            double k = y - (819 - u * u * .0005);
            p.solid(p.c * (1 - .96 * gauss(k / 2.4)) + gray(74 * gauss((k - 3.1) / 1.5)));
        }
        if (!dark) {
            hardware(p, fabs(u) - 437, y - 66, -.28, 1.09);
            hardware(p, fabs(u) - 437, y - 745, .48, 1.09);
            if (x > 66 && x < 207 && y > 151 && y < 168)
                p.solid(y < 157 ? 0xb74b26 : y > 161 ? 0x277769 : 0xe1b64f);
        }
        keyboard(p, m, x, y, n);
        return p;
    }
    double normal = lip - 5 > r - 355 ? 1 : -sin(a + .46);
    if (lens > 0) {
        double rim = gauss((lens - 3) / 1.2);
        if (seam > 6)
            p.c = p.c + gray(-normal * 55 - 19);
        else if (seam > 3)
            p.solid(steel(a - .8, n) * (dark ? .69 : .86));
        else if (seam > 0)
            p.solid(gray(9 + 18 * gauss(seam - 1)));
        else
            p.solid(gray(32 + 7 * normal + rim * 57 + 19 * gauss(lens - 1) + 8 * n));
        p.paint = 0;
        return p;
    }
    // Iridescent data layer and clear spindle. Leave enough glass transparent
    // for the rotating cover or printed label underneath to remain legible.
    p = {0, 0};
    if (r > (dark ? 311 : 305)) {
        if (r > 337)
            p.solid(gray(23 + 34 * gauss((r - 339) / .75) + 62 * gauss((r - 343) / 1.4)));
        else if (r > 319)
            p.solid(mix(prism(a, r), steel(a + .34, n), dark ? .75 : .0) + gray(n * 4 + 32 * gauss((r - 335) / 1.1)));
        else if (r > 316)
            p.solid(steel(a) * .64);
        else
            p.over(prism(a, r), .36);
    }
    if (r < 91) {
        if (r > 87)
            p.solid(steel(a) * .75);
        else if (r > 68)
            p.over(mix(0x282625, steel(a), .41), .67);
        else if (r > 65)
            p.solid(0x131212);
        else if (r > 50)
            p.solid(steel(a, n) * (.89 + .18 * cos(r * .76)));
        else if (r > 45)
            p.solid(0x111111);
        else {
            p.solid(Color(0x2b2b2b) + gray(17 * cos(a + .8) - 13 * gauss((r - 39) / 2.5)));
            for (int i = 0; i < 3; i++) {
                double t = 2 * M_PI * i / 3 - M_PI / 2, dx = u - 32 * cos(t), dy = v - 32 * sin(t);
                double b = hypot(dx, dy);
                if (b < 7)
                    p.c = b < 5.5 ? gray(200 - 12 * dy) : Color(0x0e0e0d);
            }
            if (r < 23)
                p.solid(r > 20 ? Color(0x0d0d0d) : steel(a, n) * (.8 + .21 * cos(r * .83)));
        }
    }
    double d = min(344 - r, -lip);
    p.over(0x080607, .58 * gauss(d / 12) + .15 * gauss(d / 60));
    // Studio window reflected off the stationary lid, independent of the disc angle.
    double w = x * .75 + y - .00016 * sq(x - 330);
    p.over(0x080812, .2 * step((w - 790) / 320));
    p.over(0xfffbeb, .125 * gauss((w - 545) / 213) + .10 * step((574 - w) / 8) * gauss((w - 560) / 124) +
                         .042 * gauss((w - 1192) / 40));
    p.over(0xffffff, .36 * gauss((lens + 2.5) / 1.25));
    return p;
}
Pixel winding(double x, double y, double n) {
    double r = hypot(x, y), a = atan2(y, x);
    if (r > 1)
        return {0, 0};
    double k = 1.7 * gauss(sin(a - .43) * 3.4) + .75 * gauss(cos(a + .53) * 5.2);
    double l = 19 + 15 * k + 3.1 * sin(r * 182) + 2.7 * cos(r * 422) + 2.75 * n + 4 * sin(r * 18);
    if (r > .955)
        l += 32 * gauss((r - .97) / .011) - 9;
    return {Color(l * 1.18, l * .92, l * .81), step((1 - r) * 250)};
}
Pixel hub(double x, double y, double n) {
    double r = hypot(x, y), a = atan2(y, x), c = cos(a + .68);
    if (r > 65)
        return {0, 0};
    double phase = std::remainder(a, M_PI / 3);
    double u = r * cos(phase), v = r * sin(phase);
    double hole = hypot(u - 51, v), drive = box(u - 36, v, 7.8, 6.4, 1.6);
    Color plastic = Color(0xdecdb2) * (.96 - .19 * c * gauss((r - 61) / 3));
    Color base = plastic + gray(n * 3.5 + 13 * cos(6 * a) + 21 * gauss((r - 57) / 1.2));
    if (r > 61.5)
        base = steel(a) * .72;
    if (hole < 6)
        base = hole < 4.6 ? Color(0x312f2d) : gray(125 - v * 16);
    double edge = min(41 - r, drive);
    if (edge > 0)
        base = gray(23 + 6 * sin(6 * a) - 13 * gauss((edge - 2) / 4));
    else if (edge > -2)
        base = mix(0x796d60, 0xfff4db, clamp((-edge) / 2));
    if (r < 22)
        base = gray(44 + 14 * cos(3 * a) + 18 * gauss((r - 20) / 1.1));
    if (r < 14)
        base = r > 12 ? Color(0x171513) : steel(a, n) * (.85 + .24 * sin(.8 * r));
    return {base, step(65 - r)};
}

uint32_t raster(Color c, double alpha) {
    auto ch = [alpha](double v) { return (uint32_t)(std::clamp(v, 0., 255.) * alpha + .5); };
    return (uint32_t(alpha * 255 + .5) << 24) | (ch(c.r) << 16) | (ch(c.g) << 8) | ch(c.b);
}
struct Map {
    cairo_surface_t *s;
    cairo_t *ctx;
    int size;
    explicit Map(int edge) : size(edge) {
        s = cairo_image_surface_create(CAIRO_FORMAT_ARGB32, edge, edge);
        ctx = cairo_create(s);
        cairo_scale(ctx, edge / 1000., edge / 1000.);
    }
    Map(const Map &) = delete;
    ~Map() {
        cairo_destroy(ctx);
        cairo_surface_destroy(s);
    }
    void save(const std::string &name) {
        if (cairo_surface_write_to_png(s, (name + ".png").c_str()) != CAIRO_STATUS_SUCCESS)
            std::abort();
    }
    uint32_t *row(int y) { return reinterpret_cast<uint32_t *>(cairo_image_surface_get_data(s)) + size * y; }
};
void ink(cairo_t *c, int rgb) {
    cairo_set_source_rgb(c, (rgb >> 16) / 255., ((rgb >> 8) & 255) / 255., (rgb & 255) / 255.);
}
void lettering(Map &map, int rgb, double x, double y, double size, const char *text, double anchor = 0,
               const char *face = "DejaVu Sans", bool erase = false) {
    auto c = map.ctx;
    cairo_save(c);
    cairo_select_font_face(c, face, CAIRO_FONT_SLANT_NORMAL, CAIRO_FONT_WEIGHT_BOLD);
    cairo_set_font_size(c, size);
    cairo_text_extents_t ext;
    cairo_text_extents(c, text, &ext);
    cairo_move_to(c, x - ext.x_advance * anchor, y);
    cairo_text_path(c, text);
    if (erase) {
        cairo_set_operator(c, CAIRO_OPERATOR_CLEAR);
        cairo_set_line_width(c, 1.6);
        cairo_stroke_preserve(c);
    } else
        ink(c, rgb);
    cairo_fill(c);
    cairo_restore(c);
}
void print(Map &main, Map &paint, Model m) {
    bool dark = m == Blue || m == Portable;
    const int pen = m == Portable ? 0xf3d797 : dark ? 0xf3ede1 : 0x292624;
    auto stamp = [&](double x, double y, double size, const char *text, double anchor = 0,
                     const char *face = "DejaVu Sans") {
        lettering(main, pen, x, y, size, text, anchor, face);
        lettering(paint, 0, x, y, size, text, anchor, face, true);
    };
    if (m <= HiFi) {
        stamp(55, 78, 45, "オトハリ", 0, "Noto Sans CJK JP");
        stamp(939, 73, 24,
              m == Blue   ? "S T E R E O   /   P-80"
              : m == HiFi ? "S T E R E O   /   TC-90"
                          : "A N A L O G   /   TYPE I",
              1);
        lettering(main, 0xffeed3, 835, 228, 45, "A", .5);
        lettering(main, m == Blue ? 0x29455d : 0xa1271d, 835, 287, 37, "90", .5);
        lettering(main, 0x292523, 128, 633, 23, m == HiFi ? "HIGH BIAS   ·   70 μs" : "NORMAL   ·   120 μs");
        lettering(main, 0x292523, 868, 633, 22, "S T E R E O", 1);
        auto c = main.ctx;
        ink(c, 0xc7b99c);
        cairo_move_to(c, 522, 437);
        cairo_line_to(c, 543, 450);
        cairo_line_to(c, 522, 463);
        cairo_set_line_width(c, 4);
        cairo_stroke(c);
    } else {
        if (dark)
            stamp(500, 86, 56, "オトハリ", .5, "Noto Sans CJK JP");
        else
            stamp(65, 130, 33, "オトハリ", 0, "Noto Sans CJK JP");
        stamp(dark ? 951 : 927, 556, 22, "D A C", 1);
        stamp(dark ? 951 : 927, 585, 17, "1 BIT", 1);
        auto logo = cairo_image_surface_create_from_png("cd-logo.png");
        if (cairo_surface_status(logo) != CAIRO_STATUS_SUCCESS)
            std::abort();
        for (Map *out : {&main, &paint}) {
            auto c = out->ctx;
            cairo_save(c);
            cairo_translate(c, dark ? 447 : 822, dark ? 105 : 94);
            double k = 107. / cairo_image_surface_get_width(logo);
            cairo_scale(c, k, k);
            ink(c, pen);
            if (out == &paint)
                cairo_set_operator(c, CAIRO_OPERATOR_CLEAR);
            cairo_mask_surface(c, logo, 0, 0);
            cairo_restore(c);
        }
        cairo_surface_destroy(logo);
    }
}
void plate(Model m, const std::string &name) {
    const int edge = 1080;
    Map main(edge), paint(edge), shell(edge);
    for (int j = 0; j < edge; j++) {
        auto a = main.row(j), b = paint.row(j), c = shell.row(j);
        for (int i = 0; i < edge; i++) {
            double x = (i + .5) * 1000 / edge, y = (j + .5) * 1000 / edge, n = grain(i % 47, j % 29);
            Pixel p = m <= HiFi ? cassette(m, x, y, n) : disc(m, x, y, n);
            double d = box(x - 500, y - 500, 499, 499, m == Portable ? 69 : 37);
            double alpha = m == Portable ? 1 : clamp(.5 - d);
            a[i] = raster(p.c, p.alpha * alpha);
            b[i] = raster(0xffffff, p.paint * alpha);
            c[i] = raster(0xffffff, p.shell);
        }
    }
    for (Map *out : {&main, &paint, &shell})
        cairo_surface_mark_dirty(out->s);
    print(main, paint, m);
    main.save(name);
    paint.save(name + "_housing");
    if (m == Ivory)
        shell.save("tape_shell");
}
} // namespace
int main() {
    plate(Ivory, "tape_original");
    plate(Blue, "tape_portable");
    plate(HiFi, "tape_deck");
    plate(Clear, "cd_clear");
    plate(Portable, "cd_portable");
    for (bool cap : {false, true}) {
        Map out(cap ? 256 : 384);
        for (int j = 0; j < out.size; j++)
            for (int i = 0; i < out.size; i++) {
                double x = (i + .5) * 2 / out.size - 1, y = (j + .5) * 2 / out.size - 1, n = grain(i, j);
                auto p = cap ? hub(x * 65, y * 65, n) : winding(x, y, n);
                out.row(j)[i] = raster(p.c, p.alpha);
            }
        cairo_surface_mark_dirty(out.s);
        out.save(cap ? "tape_hub" : "tape_wind");
    }
}
