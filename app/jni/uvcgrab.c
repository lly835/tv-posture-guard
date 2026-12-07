#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include <errno.h>
#include <unistd.h>
#include <poll.h>
#include <time.h>
#include <pthread.h>
#include <sys/ioctl.h>
#include <linux/usbdevice_fs.h>
#include <android/log.h>

#define LOG_TAG "DirectUvcJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#define UVC_SET_CUR 0x01
#define UVC_GET_CUR 0x81
#define UVC_VS_PROBE_CONTROL  0x01
#define UVC_VS_COMMIT_CONTROL 0x02

#define NUM_URBS 8
#define PACKETS_PER_URB 32
#define MAX_FRAME_BYTES (1024 * 1024)

// Standard MJPEG Huffman Table (ISO/IEC 10918-1 Annex K) for UVC cameras that omit DHT
static const uint8_t MJPG_DHT[420] = {
    0xFF, 0xC4, 0x01, 0xA2, 0x00, 0x00, 0x01, 0x05, 0x01, 0x01, 0x01, 0x01, 0x01, 0x01, 0x00, 0x00,
    0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A,
    0x0B, 0x01, 0x00, 0x03, 0x01, 0x01, 0x01, 0x01, 0x01, 0x01, 0x01, 0x01, 0x01, 0x00, 0x00, 0x00,
    0x00, 0x00, 0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A, 0x0B, 0x10, 0x00,
    0x02, 0x01, 0x03, 0x03, 0x02, 0x04, 0x03, 0x05, 0x05, 0x04, 0x04, 0x00, 0x00, 0x01, 0x7D, 0x01,
    0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12, 0x21, 0x31, 0x41, 0x06, 0x13, 0x51, 0x61, 0x07, 0x22,
    0x71, 0x14, 0x32, 0x81, 0x91, 0xA1, 0x08, 0x23, 0x42, 0xB1, 0xC1, 0x15, 0x52, 0xD1, 0xF0, 0x24,
    0x33, 0x62, 0x72, 0x82, 0x09, 0x0A, 0x16, 0x17, 0x18, 0x19, 0x1A, 0x25, 0x26, 0x27, 0x28, 0x29,
    0x2A, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3A, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49, 0x4A,
    0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5A, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69, 0x6A,
    0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7A, 0x83, 0x84, 0x85, 0x86, 0x87, 0x88, 0x89, 0x8A,
    0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9A, 0xA2, 0xA3, 0xA4, 0xA5, 0xA6, 0xA7, 0xA8,
    0xA9, 0xAA, 0xB2, 0xB3, 0xB4, 0xB5, 0xB6, 0xB7, 0xB8, 0xB9, 0xBA, 0xC2, 0xC3, 0xC4, 0xC5, 0xC6,
    0xC7, 0xC8, 0xC9, 0xCA, 0xD2, 0xD3, 0xD4, 0xD5, 0xD6, 0xD7, 0xD8, 0xD9, 0xDA, 0xE1, 0xE2, 0xE3,
    0xE4, 0xE5, 0xE6, 0xE7, 0xE8, 0xE9, 0xEA, 0xF1, 0xF2, 0xF3, 0xF4, 0xF5, 0xF6, 0xF7, 0xF8, 0xF9,
    0xFA, 0x11, 0x00, 0x02, 0x01, 0x02, 0x04, 0x04, 0x03, 0x04, 0x07, 0x05, 0x04, 0x04, 0x00, 0x01,
    0x02, 0x77, 0x00, 0x01, 0x02, 0x03, 0x11, 0x04, 0x05, 0x21, 0x31, 0x06, 0x12, 0x41, 0x51, 0x07,
    0x61, 0x71, 0x13, 0x22, 0x32, 0x81, 0x08, 0x14, 0x42, 0x91, 0xA1, 0xB1, 0xC1, 0x09, 0x23, 0x33,
    0x52, 0xF0, 0x15, 0x62, 0x72, 0xD1, 0x0A, 0x16, 0x24, 0x34, 0xE1, 0x25, 0xF1, 0x17, 0x18, 0x19,
    0x1A, 0x26, 0x27, 0x28, 0x29, 0x2A, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3A, 0x43, 0x44, 0x45, 0x46,
    0x47, 0x48, 0x49, 0x4A, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5A, 0x63, 0x64, 0x65, 0x66,
    0x67, 0x68, 0x69, 0x6A, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7A, 0x82, 0x83, 0x84, 0x85,
    0x86, 0x87, 0x88, 0x89, 0x8A, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9A, 0xA2, 0xA3,
    0xA4, 0xA5, 0xA6, 0xA7, 0xA8, 0xA9, 0xAA, 0xB2, 0xB3, 0xB4, 0xB5, 0xB6, 0xB7, 0xB8, 0xB9, 0xBA,
    0xC2, 0xC3, 0xC4, 0xC5, 0xC6, 0xC7, 0xC8, 0xC9, 0xCA, 0xD2, 0xD3, 0xD4, 0xD5, 0xD6, 0xD7, 0xD8,
    0xD9, 0xDA, 0xE2, 0xE3, 0xE4, 0xE5, 0xE6, 0xE7, 0xE8, 0xE9, 0xEA, 0xF2, 0xF3, 0xF4, 0xF5, 0xF6,
    0xF7, 0xF8, 0xF9, 0xFA
};

typedef struct {
    int alt_setting;
    int ep_addr;
    int max_pkt_size; // effective bytes per microframe (base * mult)
} AltOption;

typedef struct {
    int fd;
    int vs_iface;
    int bcd_uvc;
    int format_idx;
    int frame_idx;
    int width;
    int height;
    uint32_t frame_interval;
    uint32_t max_payload;
    int alt_setting;
    int ep_addr;
    int pkt_size;

    AltOption alts[16];
    int alt_count;

    volatile int running;
    pthread_t worker;
    pthread_mutex_t lock;

    uint8_t *latest_jpeg;
    int latest_len;
    uint64_t frame_count;
    uint64_t last_frame_ms;
    int recovery_count;
    char status_msg[128];
} UvcContext;

static uint64_t now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000ULL + (uint64_t)(ts.tv_nsec / 1000000ULL);
}

static uint16_t rd16(const uint8_t *p) {
    return (uint16_t)p[0] | ((uint16_t)p[1] << 8);
}

static uint32_t rd32(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static void wr16(uint8_t *p, uint16_t v) {
    p[0] = (uint8_t)(v & 0xFF);
    p[1] = (uint8_t)((v >> 8) & 0xFF);
}

static void wr32(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)(v & 0xFF);
    p[1] = (uint8_t)((v >> 8) & 0xFF);
    p[2] = (uint8_t)((v >> 16) & 0xFF);
    p[3] = (uint8_t)((v >> 24) & 0xFF);
}

static int parse_descriptors(UvcContext *ctx, const uint8_t *desc, int len, int want_w, int want_h) {
    int cur_iface = -1;
    int cur_alt = 0;
    int cur_class = -1;
    int cur_subclass = -1;

    int in_mjpeg_fmt = 0;
    int mjpeg_fmt_idx = -1;

    int best_frame_idx = -1;
    int best_w = 0, best_h = 0;
    int best_diff = 1 << 30;
    uint32_t best_interval = 333333;

    ctx->bcd_uvc = 0x0100;
    ctx->alt_count = 0;

    int pos = 0;
    while (pos + 2 <= len) {
        int bLen = desc[pos];
        int bType = desc[pos + 1];
        if (bLen < 2 || pos + bLen > len) break;

        if (bType == 0x04 && bLen >= 9) { // INTERFACE
            cur_iface = desc[pos + 2];
            cur_alt = desc[pos + 3];
            cur_class = desc[pos + 5];
            cur_subclass = desc[pos + 6];
        } else if (bType == 0x05 && bLen >= 7) { // ENDPOINT
            if (cur_iface == ctx->vs_iface && cur_alt > 0) {
                int ep_addr = desc[pos + 2];
                int bmAttr = desc[pos + 3];
                if ((ep_addr & 0x80) && ((bmAttr & 0x03) == 1)) { // ISO IN
                    uint16_t raw_mps = rd16(desc + pos + 4);
                    int base = raw_mps & 0x07FF;
                    int mult = ((raw_mps >> 11) & 0x03) + 1;
                    int eff = base * mult;
                    if (eff > 0 && ctx->alt_count < 16) {
                        ctx->alts[ctx->alt_count].alt_setting = cur_alt;
                        ctx->alts[ctx->alt_count].ep_addr = ep_addr;
                        ctx->alts[ctx->alt_count].max_pkt_size = eff;
                        ctx->alt_count++;
                        LOGI("Parsed VS alt=%d ep=0x%02x raw_mps=0x%04x eff=%d", cur_alt, ep_addr, raw_mps, eff);
                    }
                }
            }
        } else if (bType == 0x24 && bLen >= 3) { // CS_INTERFACE
            int sub = desc[pos + 2];
            if (cur_class == 14 && cur_subclass == 1 && sub == 0x01 && bLen >= 5) { // VC_HEADER
                ctx->bcd_uvc = rd16(desc + pos + 3);
                LOGI("UVC bcdUVC=0x%04x", ctx->bcd_uvc);
            } else if (cur_iface == ctx->vs_iface) {
                if (sub == 0x06 && bLen >= 4) { // VS_FORMAT_MJPEG
                    mjpeg_fmt_idx = desc[pos + 3];
                    in_mjpeg_fmt = 1;
                    LOGI("Found VS_FORMAT_MJPEG format_idx=%d", mjpeg_fmt_idx);
                } else if (sub == 0x04 || sub == 0x10) { // Uncompressed or other format
                    in_mjpeg_fmt = 0;
                } else if (sub == 0x07 && in_mjpeg_fmt && bLen >= 26) { // VS_FRAME_MJPEG
                    int fidx = desc[pos + 3];
                    int fw = rd16(desc + pos + 5);
                    int fh = rd16(desc + pos + 7);
                    uint32_t def_int = rd32(desc + pos + 21);
                    int n_int = desc[pos + 25];
                    // Prefer ~15fps (666666) if available in discrete intervals, else default
                    uint32_t chosen_int = def_int;
                    if (n_int > 0 && pos + 26 + n_int * 4 <= pos + bLen) {
                        uint32_t target = 666666; // 15 fps
                        uint32_t best_idiff = 0xFFFFFFFFU;
                        for (int k = 0; k < n_int; k++) {
                            uint32_t iv = rd32(desc + pos + 26 + k * 4);
                            if (iv >= 333333 && iv <= 2000000) {
                                uint32_t d = (iv > target) ? (iv - target) : (target - iv);
                                if (d < best_idiff) {
                                    best_idiff = d;
                                    chosen_int = iv;
                                }
                            }
                        }
                    }
                    LOGI("  MJPEG frame_idx=%d %dx%d def_iv=%u chosen_iv=%u", fidx, fw, fh, def_int, chosen_int);
                    int diff = abs(fw - want_w) + abs(fh - want_h);
                    if (diff < best_diff) {
                        best_diff = diff;
                        best_frame_idx = fidx;
                        best_w = fw;
                        best_h = fh;
                        best_interval = chosen_int;
                    }
                }
            }
        }
        pos += bLen;
    }

    if (mjpeg_fmt_idx < 0 || best_frame_idx < 0 || ctx->alt_count == 0) {
        LOGE("Descriptor parse failed: fmt=%d frame=%d alts=%d", mjpeg_fmt_idx, best_frame_idx, ctx->alt_count);
        return -1;
    }

    ctx->format_idx = mjpeg_fmt_idx;
    ctx->frame_idx = best_frame_idx;
    ctx->width = best_w;
    ctx->height = best_h;
    ctx->frame_interval = best_interval;
    LOGI("Selected MJPEG fmt=%d frame=%d (%dx%d) iv=%u", ctx->format_idx, ctx->frame_idx, ctx->width, ctx->height, ctx->frame_interval);
    return 0;
}

static int uvc_ctrl(int fd, uint8_t req_type, uint8_t req, uint16_t val, uint16_t idx, uint8_t *buf, uint16_t len) {
    struct usbdevfs_ctrltransfer ct;
    memset(&ct, 0, sizeof(ct));
    ct.bRequestType = req_type;
    ct.bRequest = req;
    ct.wValue = val;
    ct.wIndex = idx;
    ct.wLength = len;
    ct.timeout = 1000;
    ct.data = buf;
    return ioctl(fd, USBDEVFS_CONTROL, &ct);
}

static int set_alt_setting(int fd, int iface, int alt) {
    struct usbdevfs_setinterface si;
    si.interface = (unsigned int)iface;
    si.altsetting = (unsigned int)alt;
    return ioctl(fd, USBDEVFS_SETINTERFACE, &si);
}

static int negotiate_uvc(UvcContext *ctx) {
    int ctrl_len = (ctx->bcd_uvc >= 0x0110) ? 34 : 26;
    uint8_t probe[34];
    memset(probe, 0, sizeof(probe));
    wr16(probe + 0, 0x0001); // bmHint = dwFrameInterval
    probe[2] = (uint8_t)ctx->format_idx;
    probe[3] = (uint8_t)ctx->frame_idx;
    wr32(probe + 4, ctx->frame_interval);

    // 1. SET_CUR PROBE
    int r = uvc_ctrl(ctx->fd, 0x21, UVC_SET_CUR, (UVC_VS_PROBE_CONTROL << 8), (uint16_t)ctx->vs_iface, probe, (uint16_t)ctrl_len);
    if (r < 0 && ctrl_len == 34) {
        ctrl_len = 26;
        r = uvc_ctrl(ctx->fd, 0x21, UVC_SET_CUR, (UVC_VS_PROBE_CONTROL << 8), (uint16_t)ctx->vs_iface, probe, (uint16_t)ctrl_len);
    }
    if (r < 0) {
        LOGE("VS_PROBE SET_CUR failed: errno=%d (%s)", errno, strerror(errno));
        return -1;
    }

    // 2. GET_CUR PROBE
    memset(probe, 0, sizeof(probe));
    r = uvc_ctrl(ctx->fd, 0xA1, UVC_GET_CUR, (UVC_VS_PROBE_CONTROL << 8), (uint16_t)ctx->vs_iface, probe, (uint16_t)ctrl_len);
    if (r < 0) {
        LOGE("VS_PROBE GET_CUR failed: errno=%d (%s)", errno, strerror(errno));
        return -1;
    }

    uint32_t max_frame = rd32(probe + 18);
    uint32_t max_payload = rd32(probe + 22);
    LOGI("Negotiated UVC(%dB): fmt=%d frame=%d iv=%u maxFrame=%u maxPayload=%u",
         ctrl_len, probe[2], probe[3], rd32(probe + 4), max_frame, max_payload);

    // 3. SET_CUR COMMIT
    r = uvc_ctrl(ctx->fd, 0x21, UVC_SET_CUR, (UVC_VS_COMMIT_CONTROL << 8), (uint16_t)ctx->vs_iface, probe, (uint16_t)ctrl_len);
    if (r < 0) {
        LOGE("VS_COMMIT SET_CUR failed: errno=%d (%s)", errno, strerror(errno));
        return -1;
    }

    // Choose smallest alt setting with max_pkt_size >= max_payload (or largest available)
    int best_idx = -1;
    for (int i = 0; i < ctx->alt_count; i++) {
        if (ctx->alts[i].max_pkt_size >= (int)max_payload) {
            if (best_idx < 0 || ctx->alts[i].max_pkt_size < ctx->alts[best_idx].max_pkt_size) {
                best_idx = i;
            }
        }
    }
    if (best_idx < 0) {
        // Pick largest available
        best_idx = 0;
        for (int i = 1; i < ctx->alt_count; i++) {
            if (ctx->alts[i].max_pkt_size > ctx->alts[best_idx].max_pkt_size) {
                best_idx = i;
            }
        }
    }

    ctx->max_payload = max_payload;
    ctx->alt_setting = ctx->alts[best_idx].alt_setting;
    ctx->ep_addr = ctx->alts[best_idx].ep_addr;
    ctx->pkt_size = ctx->alts[best_idx].max_pkt_size;
    LOGI("Chosen alt=%d ep=0x%02x pkt_size=%d (needed %u)", ctx->alt_setting, ctx->ep_addr, ctx->pkt_size, max_payload);
    return 0;
}

// Verify SOI/EOI and inject standard Huffman table (DHT) if missing
static uint8_t *finalize_mjpeg_frame(const uint8_t *raw, int raw_len, int *out_len) {
    if (raw_len < 128) return NULL;
    // Find SOI (FF D8)
    int soi = -1;
    for (int i = 0; i < raw_len - 1 && i < 64; i++) {
        if (raw[i] == 0xFF && raw[i + 1] == 0xD8) {
            soi = i;
            break;
        }
    }
    if (soi < 0) return NULL;

    // Scan segments for DHT (FF C4) and SOS (FF DA)
    int has_dht = 0;
    int sos_pos = -1;
    int p = soi + 2;
    while (p + 4 <= raw_len) {
        if (raw[p] != 0xFF) break;
        while (p < raw_len && raw[p] == 0xFF) p++;
        if (p >= raw_len) break;
        uint8_t marker = raw[p++];
        if (marker == 0xDA) { // SOS
            sos_pos = p - 2;
            break;
        }
        if (marker == 0xC4) {
            has_dht = 1;
        }
        if (marker == 0xD8 || marker == 0xD9 || (marker >= 0xD0 && marker <= 0xD7)) {
            continue;
        }
        if (p + 2 > raw_len) break;
        int seg_len = ((int)raw[p] << 8) | raw[p + 1];
        if (seg_len < 2 || p + seg_len > raw_len) break;
        p += seg_len;
    }

    int body_len = raw_len - soi;
    // Check if EOI (FF D9) exists near the end; if not, append FF D9
    int has_eoi = (body_len >= 2 && raw[raw_len - 2] == 0xFF && raw[raw_len - 1] == 0xD9);
    int extra_eoi = has_eoi ? 0 : 2;

    if (!has_dht && sos_pos > soi) {
        int prefix = sos_pos - soi;
        int suffix = raw_len - sos_pos;
        int total = prefix + (int)sizeof(MJPG_DHT) + suffix + extra_eoi;
        uint8_t *out = (uint8_t *)malloc((size_t)total);
        if (!out) return NULL;
        memcpy(out, raw + soi, (size_t)prefix);
        memcpy(out + prefix, MJPG_DHT, sizeof(MJPG_DHT));
        memcpy(out + prefix + sizeof(MJPG_DHT), raw + sos_pos, (size_t)suffix);
        if (extra_eoi) {
            out[total - 2] = 0xFF;
            out[total - 1] = 0xD9;
        }
        *out_len = total;
        return out;
    } else {
        int total = body_len + extra_eoi;
        uint8_t *out = (uint8_t *)malloc((size_t)total);
        if (!out) return NULL;
        memcpy(out, raw + soi, (size_t)body_len);
        if (extra_eoi) {
            out[total - 2] = 0xFF;
            out[total - 1] = 0xD9;
        }
        *out_len = total;
        return out;
    }
}

static void *uvc_stream_thread(void *arg) {
    UvcContext *ctx = (UvcContext *)arg;
    uint8_t *frame_buf = (uint8_t *)malloc(MAX_FRAME_BYTES);
    if (!frame_buf) return NULL;

    size_t urb_struct_sz = sizeof(struct usbdevfs_urb) + PACKETS_PER_URB * sizeof(struct usbdevfs_iso_packet_desc);

    while (ctx->running) {
        set_alt_setting(ctx->fd, ctx->vs_iface, 0);
        if (negotiate_uvc(ctx) < 0) {
            pthread_mutex_lock(&ctx->lock);
            snprintf(ctx->status_msg, sizeof(ctx->status_msg), "UVC 协商失败，稍后自愈重试");
            pthread_mutex_unlock(&ctx->lock);
            usleep(1000000);
            continue;
        }
        if (set_alt_setting(ctx->fd, ctx->vs_iface, ctx->alt_setting) < 0) {
            LOGE("SETINTERFACE alt=%d failed: errno=%d (%s)", ctx->alt_setting, errno, strerror(errno));
            pthread_mutex_lock(&ctx->lock);
            snprintf(ctx->status_msg, sizeof(ctx->status_msg), "UVC 切换端口失败 (errno=%d)", errno);
            pthread_mutex_unlock(&ctx->lock);
            usleep(1000000);
            continue;
        }

        int buf_sz = ctx->pkt_size * PACKETS_PER_URB;
        struct usbdevfs_urb *urbs[NUM_URBS];
        uint8_t *urb_bufs[NUM_URBS];
        int submitted[NUM_URBS];
        memset(urbs, 0, sizeof(urbs));
        memset(urb_bufs, 0, sizeof(urb_bufs));
        memset(submitted, 0, sizeof(submitted));

        int alloc_ok = 1;
        for (int i = 0; i < NUM_URBS; i++) {
            urbs[i] = (struct usbdevfs_urb *)calloc(1, urb_struct_sz);
            urb_bufs[i] = (uint8_t *)malloc((size_t)buf_sz);
            if (!urbs[i] || !urb_bufs[i]) {
                alloc_ok = 0;
                break;
            }
            urbs[i]->type = USBDEVFS_URB_TYPE_ISO;
            urbs[i]->endpoint = (unsigned char)ctx->ep_addr;
            urbs[i]->flags = USBDEVFS_URB_ISO_ASAP;
            urbs[i]->buffer = urb_bufs[i];
            urbs[i]->buffer_length = buf_sz;
            urbs[i]->number_of_packets = PACKETS_PER_URB;
            urbs[i]->usercontext = (void *)(intptr_t)i;
            for (int k = 0; k < PACKETS_PER_URB; k++) {
                urbs[i]->iso_frame_desc[k].length = (unsigned int)ctx->pkt_size;
            }
            if (ioctl(ctx->fd, USBDEVFS_SUBMITURB, urbs[i]) == 0) {
                submitted[i] = 1;
            } else {
                LOGE("Initial SUBMITURB %d failed: errno=%d (%s)", i, errno, strerror(errno));
                alloc_ok = 0;
                break;
            }
        }

        if (alloc_ok) {
            pthread_mutex_lock(&ctx->lock);
            snprintf(ctx->status_msg, sizeof(ctx->status_msg), "USB Host 直连 UVC 省电间歇采集 (%dx%d MJPG)", ctx->width, ctx->height);
            pthread_mutex_unlock(&ctx->lock);

            int cur_len = 0;
            int last_fid = -1;
            int frame_err = 0;
            int burst_frames = 0;
            int fatal_enodev = 0;
            uint64_t burst_start_ms = now_ms();
            uint64_t last_rx_ms = burst_start_ms;

            // Burst-Grab-Idle: capture 3 frames (~150-350ms so AE/AWB converges), then drop to alt=0 idle for 2.5s!
            // Cuts USB camera power & heat by ~85% to prevent TV USB port brownout resets.
            while (ctx->running && burst_frames < 3 && (now_ms() - burst_start_ms) < 2200) {
                struct pollfd pfd;
                pfd.fd = ctx->fd;
                pfd.events = POLLOUT;
                int pr = poll(&pfd, 1, 400);
                if (pr < 0) {
                    if (errno == EINTR) continue;
                    LOGE("poll error: %d (%s)", errno, strerror(errno));
                    if (errno == ENODEV || errno == EBADF) fatal_enodev = 1;
                    break;
                }
                if (pr == 0) {
                    if (now_ms() - last_rx_ms > 2000) {
                        LOGW("UVC burst stalled >2s -> self-heal!");
                        ctx->recovery_count++;
                        break;
                    }
                    continue;
                }

                struct usbdevfs_urb *reaped = NULL;
                while (ioctl(ctx->fd, USBDEVFS_REAPURBNDELAY, &reaped) == 0 && reaped != NULL) {
                    int idx = (int)(intptr_t)reaped->usercontext;
                    if (idx >= 0 && idx < NUM_URBS) submitted[idx] = 0;

                    if (reaped->status == -ENODEV || reaped->status == -ESHUTDOWN) {
                        fatal_enodev = 1;
                    } else if (reaped->status == 0) {
                        uint8_t *base = (uint8_t *)reaped->buffer;
                        for (int k = 0; k < reaped->number_of_packets; k++) {
                            struct usbdevfs_iso_packet_desc *pd = &reaped->iso_frame_desc[k];
                            if (pd->status != 0 || pd->actual_length < 2) continue;
                            uint8_t *pkt = base + k * ctx->pkt_size;
                            int hlen = pkt[0];
                            uint8_t bmh = pkt[1];
                            if (hlen < 2 || hlen > (int)pd->actual_length) continue;

                            int fid = bmh & 0x01;
                            int eof = (bmh & 0x02) != 0;
                            int err = (bmh & 0x40) != 0;

                            if (last_fid >= 0 && fid != last_fid) {
                                if (!frame_err && cur_len > 1024) {
                                    int jpg_len = 0;
                                    uint8_t *jpg = finalize_mjpeg_frame(frame_buf, cur_len, &jpg_len);
                                    if (jpg) {
                                        last_rx_ms = now_ms();
                                        burst_frames++;
                                        pthread_mutex_lock(&ctx->lock);
                                        if (ctx->latest_jpeg) free(ctx->latest_jpeg);
                                        ctx->latest_jpeg = jpg;
                                        ctx->latest_len = jpg_len;
                                        ctx->frame_count++;
                                        ctx->last_frame_ms = last_rx_ms;
                                        pthread_mutex_unlock(&ctx->lock);
                                    }
                                }
                                cur_len = 0;
                                frame_err = 0;
                            }
                            last_fid = fid;

                            if (err) {
                                frame_err = 1;
                                continue;
                            }

                            int pay_len = (int)pd->actual_length - hlen;
                            if (pay_len > 0 && !frame_err) {
                                if (cur_len + pay_len <= MAX_FRAME_BYTES) {
                                    memcpy(frame_buf + cur_len, pkt + hlen, (size_t)pay_len);
                                    cur_len += pay_len;
                                } else {
                                    frame_err = 1;
                                }
                            }

                            if (eof) {
                                if (!frame_err && cur_len > 1024) {
                                    int jpg_len = 0;
                                    uint8_t *jpg = finalize_mjpeg_frame(frame_buf, cur_len, &jpg_len);
                                    if (jpg) {
                                        last_rx_ms = now_ms();
                                        burst_frames++;
                                        pthread_mutex_lock(&ctx->lock);
                                        if (ctx->latest_jpeg) free(ctx->latest_jpeg);
                                        ctx->latest_jpeg = jpg;
                                        ctx->latest_len = jpg_len;
                                        ctx->frame_count++;
                                        ctx->last_frame_ms = last_rx_ms;
                                        pthread_mutex_unlock(&ctx->lock);
                                    }
                                }
                                cur_len = 0;
                                frame_err = 0;
                                last_fid = -1;
                            }
                        }
                    }

                    // Only resubmit if we still need frames in this burst
                    if (ctx->running && !fatal_enodev && burst_frames < 3 && idx >= 0 && idx < NUM_URBS) {
                        for (int k = 0; k < PACKETS_PER_URB; k++) {
                            reaped->iso_frame_desc[k].length = (unsigned int)ctx->pkt_size;
                            reaped->iso_frame_desc[k].actual_length = 0;
                            reaped->iso_frame_desc[k].status = 0;
                        }
                        if (ioctl(ctx->fd, USBDEVFS_SUBMITURB, reaped) == 0) {
                            submitted[idx] = 1;
                        } else {
                            if (errno == ENODEV) fatal_enodev = 1;
                            LOGE("Resubmit URB failed: %d (%s)", errno, strerror(errno));
                            break;
                        }
                    }
                    reaped = NULL;
                }
                if (fatal_enodev) break;
            }
            if (fatal_enodev) {
                LOGW("USB device disconnected (ENODEV), stopping worker for clean Java reopen");
                ctx->running = 0;
            }
        }

        // Clean teardown of all URBs & drop to alt=0 (ZERO USB bandwidth / low power idle!)
        for (int i = 0; i < NUM_URBS; i++) {
            if (submitted[i] && urbs[i]) {
                ioctl(ctx->fd, USBDEVFS_DISCARDURB, urbs[i]);
            }
        }
        for (int tries = 0; tries < 20; tries++) {
            struct usbdevfs_urb *tmp = NULL;
            if (ioctl(ctx->fd, USBDEVFS_REAPURBNDELAY, &tmp) != 0) break;
        }
        for (int i = 0; i < NUM_URBS; i++) {
            if (urb_bufs[i]) free(urb_bufs[i]);
            if (urbs[i]) free(urbs[i]);
        }

        set_alt_setting(ctx->fd, ctx->vs_iface, 0);
        // Sleep 2.4s in zero-bandwidth idle (interruptible in 100ms slices for fast stop on screen-off)
        for (int s = 0; s < 24 && ctx->running; s++) {
            usleep(100000);
        }
    }

    free(frame_buf);
    return NULL;
}

JNIEXPORT jlong JNICALL
Java_com_tvposture_guard_DirectUvcGrabber_nativeStart(
        JNIEnv *env, jclass clazz, jint fd, jbyteArray rawDescArr, jint vsIface, jint wantW, jint wantH) {
    if (fd < 0 || rawDescArr == NULL) return 0;
    jsize len = (*env)->GetArrayLength(env, rawDescArr);
    jbyte *bytes = (*env)->GetByteArrayElements(env, rawDescArr, NULL);
    if (!bytes) return 0;

    UvcContext *ctx = (UvcContext *)calloc(1, sizeof(UvcContext));
    if (!ctx) {
        (*env)->ReleaseByteArrayElements(env, rawDescArr, bytes, JNI_ABORT);
        return 0;
    }
    ctx->fd = fd;
    ctx->vs_iface = vsIface;
    pthread_mutex_init(&ctx->lock, NULL);
    snprintf(ctx->status_msg, sizeof(ctx->status_msg), "正在初始化 USB Host UVC...");

    int ok = parse_descriptors(ctx, (const uint8_t *)bytes, (int)len, wantW, wantH);
    (*env)->ReleaseByteArrayElements(env, rawDescArr, bytes, JNI_ABORT);

    if (ok < 0) {
        pthread_mutex_destroy(&ctx->lock);
        free(ctx);
        return 0;
    }

    ctx->running = 1;
    if (pthread_create(&ctx->worker, NULL, uvc_stream_thread, ctx) != 0) {
        pthread_mutex_destroy(&ctx->lock);
        free(ctx);
        return 0;
    }
    return (jlong)(intptr_t)ctx;
}

JNIEXPORT jbyteArray JNICALL
Java_com_tvposture_guard_DirectUvcGrabber_nativeGetLatestJpeg(JNIEnv *env, jclass clazz, jlong handle) {
    if (handle == 0) return NULL;
    UvcContext *ctx = (UvcContext *)(intptr_t)handle;
    pthread_mutex_lock(&ctx->lock);
    if (!ctx->latest_jpeg || ctx->latest_len <= 0) {
        pthread_mutex_unlock(&ctx->lock);
        return NULL;
    }
    jbyteArray arr = (*env)->NewByteArray(env, ctx->latest_len);
    if (arr) {
        (*env)->SetByteArrayRegion(env, arr, 0, ctx->latest_len, (const jbyte *)ctx->latest_jpeg);
    }
    pthread_mutex_unlock(&ctx->lock);
    return arr;
}

JNIEXPORT jstring JNICALL
Java_com_tvposture_guard_DirectUvcGrabber_nativeGetInfo(JNIEnv *env, jclass clazz, jlong handle) {
    if (handle == 0) return (*env)->NewStringUTF(env, "");
    UvcContext *ctx = (UvcContext *)(intptr_t)handle;
    char buf[256];
    pthread_mutex_lock(&ctx->lock);
    snprintf(buf, sizeof(buf), "%dx%d|frames=%llu|heals=%d|%s",
             ctx->width, ctx->height, (unsigned long long)ctx->frame_count, ctx->recovery_count, ctx->status_msg);
    pthread_mutex_unlock(&ctx->lock);
    return (*env)->NewStringUTF(env, buf);
}

JNIEXPORT jlong JNICALL
Java_com_tvposture_guard_DirectUvcGrabber_nativeGetFrameCount(JNIEnv *env, jclass clazz, jlong handle) {
    if (handle == 0) return 0;
    UvcContext *ctx = (UvcContext *)(intptr_t)handle;
    pthread_mutex_lock(&ctx->lock);
    jlong c = (jlong)ctx->frame_count;
    pthread_mutex_unlock(&ctx->lock);
    return c;
}

JNIEXPORT jboolean JNICALL
Java_com_tvposture_guard_DirectUvcGrabber_nativeIsRunning(JNIEnv *env, jclass clazz, jlong handle) {
    if (handle == 0) return JNI_FALSE;
    UvcContext *ctx = (UvcContext *)(intptr_t)handle;
    return ctx->running ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_tvposture_guard_DirectUvcGrabber_nativeStop(JNIEnv *env, jclass clazz, jlong handle) {
    if (handle == 0) return;
    UvcContext *ctx = (UvcContext *)(intptr_t)handle;
    ctx->running = 0;
    pthread_join(ctx->worker, NULL);
    pthread_mutex_lock(&ctx->lock);
    if (ctx->latest_jpeg) {
        free(ctx->latest_jpeg);
        ctx->latest_jpeg = NULL;
    }
    pthread_mutex_unlock(&ctx->lock);
    pthread_mutex_destroy(&ctx->lock);
    free(ctx);
}
