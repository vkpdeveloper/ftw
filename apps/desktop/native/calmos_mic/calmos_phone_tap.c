// calmos-phone-tap: records what the Mac plays into "CalmOS Phone", for the phone.
//
//   calmos-phone-tap <tap UID> [--switch <output UID>]
//   calmos-phone-tap --restore <output UID>
//
// The CalmOS Phone driver (Makefile, DRIVER_OUT) is BlackHole with two devices
// on one ring buffer: "CalmOS Phone", a visible output that apps play into, and
// "CalmOS Phone Tap", a hidden input with the same samples. The helper opens
// the tap by its UID (CalmOS passes CalmOSPhone_2_UID) and writes what it hears
// to stdout as 48 kHz stereo signed 16-bit little-endian PCM, for CalmOS to
// stream to the phone. It prints "ready" on stderr once the tap runs, stops
// when stdin closes (CalmOS quit or stopped it) or on SIGTERM, and prints the
// problem on stderr and exits 1 otherwise.
//
// With --switch, the Mac's default output and alert output become CalmOS Phone
// while it runs, so the Mac's own speakers stay quiet, and go back to what they
// were when it stops, however it stops short of a kill -9. --restore does only
// the going back: CalmOS runs it at launch in case a crash left the Mac on
// CalmOS Phone with nothing playing it.
//
// Latency matters more than gaps: the helper keeps at most about 100 ms and
// drops the oldest audio when CalmOS can't keep up.
#include <CoreAudio/CoreAudio.h>
#include <CoreFoundation/CoreFoundation.h>
#include <errno.h>
#include <pthread.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#define RATE 48000.0
#define CHANNELS 2
#define RING_FRAMES 16384 // a power of two, about 0.34 s at 48 kHz
#define MAX_QUEUED_FRAMES 4800 // 100 ms

static int16_t ring[RING_FRAMES * CHANNELS];
static _Atomic uint64_t written; // frames the IOProc has put in, ever
static _Atomic uint64_t sent;    // frames written to stdout, ever
static volatile sig_atomic_t quit;

static void fail(const char *what, OSStatus status) {
  fprintf(stderr, "calmos-phone-tap: %s (%d)\n", what, (int)status);
  exit(1);
}

static void on_signal(int sig) {
  (void)sig;
  quit = 1;
}

static int16_t to_s16(float s) {
  if (s > 1.0f) s = 1.0f;
  if (s < -1.0f) s = -1.0f;
  return (int16_t)(s * 32767.0f);
}

static OSStatus record(AudioObjectID device, const AudioTimeStamp *now, const AudioBufferList *in,
                       const AudioTimeStamp *in_time, AudioBufferList *out, const AudioTimeStamp *out_time,
                       void *context) {
  (void)device; (void)now; (void)in_time; (void)out; (void)out_time; (void)context;
  if (!in || in->mNumberBuffers == 0) return noErr;
  uint64_t w = atomic_load_explicit(&written, memory_order_relaxed);
  const AudioBuffer *first = &in->mBuffers[0];
  UInt32 ch0 = first->mNumberChannels ? first->mNumberChannels : 1;
  UInt32 frames = first->mDataByteSize / (ch0 * sizeof(float));
  for (UInt32 f = 0; f < frames; f++) {
    float left, right;
    if (in->mNumberBuffers == 1) {
      // Interleaved, the way BlackHole publishes it.
      const float *src = (const float *)first->mData + (size_t)f * ch0;
      left = src[0];
      right = ch0 > 1 ? src[1] : src[0];
    } else {
      left = ((const float *)in->mBuffers[0].mData)[f];
      right = ((const float *)in->mBuffers[1].mData)[f];
    }
    int16_t *dst = &ring[(w % RING_FRAMES) * CHANNELS];
    dst[0] = (int16_t)CFSwapInt16HostToLittle((uint16_t)to_s16(left));
    dst[1] = (int16_t)CFSwapInt16HostToLittle((uint16_t)to_s16(right));
    w++;
  }
  atomic_store_explicit(&written, w, memory_order_release);
  return noErr;
}

static AudioObjectID device_for(const char *uid, int must) {
  CFStringRef name = CFStringCreateWithCString(NULL, uid, kCFStringEncodingUTF8);
  AudioObjectID device = kAudioObjectUnknown;
  UInt32 size = sizeof(device);
  AudioObjectPropertyAddress address = {kAudioHardwarePropertyTranslateUIDToDevice,
                                        kAudioObjectPropertyScopeGlobal, kAudioObjectPropertyElementMain};
  OSStatus status = AudioObjectGetPropertyData(kAudioObjectSystemObject, &address, sizeof(name), &name, &size, &device);
  CFRelease(name);
  if (must && status != noErr) fail("could not look up the CalmOS Phone driver", status);
  if (must && device == kAudioObjectUnknown) fail("the CalmOS Phone driver is not installed", 0);
  return status == noErr ? device : kAudioObjectUnknown;
}

static AudioObjectID get_default(AudioObjectPropertySelector which) {
  AudioObjectPropertyAddress address = {which, kAudioObjectPropertyScopeGlobal, kAudioObjectPropertyElementMain};
  AudioObjectID device = kAudioObjectUnknown;
  UInt32 size = sizeof(device);
  if (AudioObjectGetPropertyData(kAudioObjectSystemObject, &address, 0, NULL, &size, &device) != noErr) return kAudioObjectUnknown;
  return device;
}

static void set_default(AudioObjectPropertySelector which, AudioObjectID device) {
  if (device == kAudioObjectUnknown) return;
  AudioObjectPropertyAddress address = {which, kAudioObjectPropertyScopeGlobal, kAudioObjectPropertyElementMain};
  AudioObjectSetPropertyData(kAudioObjectSystemObject, &address, 0, NULL, sizeof(device), &device);
}

static UInt32 get_u32(AudioObjectID device, AudioObjectPropertySelector selector, AudioObjectPropertyScope scope) {
  AudioObjectPropertyAddress address = {selector, scope, kAudioObjectPropertyElementMain};
  UInt32 value = 0, size = sizeof(value);
  if (AudioObjectGetPropertyData(device, &address, 0, NULL, &size, &value) != noErr) return 0;
  return value;
}

static int has_output(AudioObjectID device) {
  AudioObjectPropertyAddress address = {kAudioDevicePropertyStreams, kAudioObjectPropertyScopeOutput,
                                        kAudioObjectPropertyElementMain};
  UInt32 size = 0;
  return AudioObjectGetPropertyDataSize(device, &address, 0, NULL, &size) == noErr && size > 0;
}

/** Where the Mac's sound goes back to when it was already on CalmOS Phone: the built-in speakers, else any other output. */
static AudioObjectID other_output(AudioObjectID ours) {
  AudioObjectPropertyAddress address = {kAudioHardwarePropertyDevices, kAudioObjectPropertyScopeGlobal,
                                        kAudioObjectPropertyElementMain};
  UInt32 size = 0;
  if (AudioObjectGetPropertyDataSize(kAudioObjectSystemObject, &address, 0, NULL, &size) != noErr || size == 0) return kAudioObjectUnknown;
  AudioObjectID *devices = malloc(size);
  if (!devices) return kAudioObjectUnknown;
  AudioObjectID found = kAudioObjectUnknown;
  if (AudioObjectGetPropertyData(kAudioObjectSystemObject, &address, 0, NULL, &size, devices) == noErr) {
    for (UInt32 i = 0; i < size / sizeof(AudioObjectID); i++) {
      AudioObjectID d = devices[i];
      if (d == ours || !has_output(d) || get_u32(d, kAudioDevicePropertyIsHidden, kAudioObjectPropertyScopeGlobal)) continue;
      if (get_u32(d, kAudioDevicePropertyTransportType, kAudioObjectPropertyScopeGlobal) == kAudioDeviceTransportTypeBuiltIn) {
        found = d;
        break;
      }
      if (found == kAudioObjectUnknown) found = d;
    }
  }
  free(devices);
  return found;
}

static AudioObjectID ours = kAudioObjectUnknown, before_output = kAudioObjectUnknown, before_alert = kAudioObjectUnknown;

static void switch_to_phone(void) {
  AudioObjectID output = get_default(kAudioHardwarePropertyDefaultOutputDevice);
  AudioObjectID alert = get_default(kAudioHardwarePropertyDefaultSystemOutputDevice);
  before_output = output == ours ? other_output(ours) : output;
  before_alert = alert == ours ? before_output : alert;
  set_default(kAudioHardwarePropertyDefaultOutputDevice, ours);
  set_default(kAudioHardwarePropertyDefaultSystemOutputDevice, ours);
}

/** Puts the Mac back on [output] and [alert], unless someone picked another output meanwhile. */
static void switch_back(AudioObjectID output, AudioObjectID alert) {
  if (output == kAudioObjectUnknown) output = other_output(ours);
  if (alert == kAudioObjectUnknown) alert = output;
  if (get_default(kAudioHardwarePropertyDefaultOutputDevice) == ours) set_default(kAudioHardwarePropertyDefaultOutputDevice, output);
  if (get_default(kAudioHardwarePropertyDefaultSystemOutputDevice) == ours) set_default(kAudioHardwarePropertyDefaultSystemOutputDevice, alert);
}

static void *watch_stdin(void *arg) {
  (void)arg;
  char buf[256];
  while (read(STDIN_FILENO, buf, sizeof(buf)) > 0) {}
  quit = 1;
  return NULL;
}

static int write_all(const void *data, size_t length) {
  const uint8_t *p = data;
  while (length) {
    ssize_t n = write(STDOUT_FILENO, p, length);
    if (n < 0 && errno == EINTR) continue;
    if (n <= 0) return -1;
    p += n;
    length -= (size_t)n;
  }
  return 0;
}

int main(int argc, char **argv) {
  if (argc == 3 && strcmp(argv[1], "--restore") == 0) {
    ours = device_for(argv[2], 0);
    if (ours != kAudioObjectUnknown) switch_back(kAudioObjectUnknown, kAudioObjectUnknown);
    return 0;
  }
  const char *switch_uid = NULL;
  if (argc == 4 && strcmp(argv[2], "--switch") == 0) switch_uid = argv[3];
  else if (argc != 2) {
    fprintf(stderr, "usage: calmos-phone-tap <tap UID> [--switch <output UID>]\n       calmos-phone-tap --restore <output UID>\n");
    return 2;
  }
  signal(SIGPIPE, SIG_IGN);
  signal(SIGTERM, on_signal);
  signal(SIGINT, on_signal);
  signal(SIGHUP, on_signal);

  AudioObjectID tap = device_for(argv[1], 1);
  AudioObjectPropertyAddress rate_address = {kAudioDevicePropertyNominalSampleRate, kAudioObjectPropertyScopeGlobal,
                                             kAudioObjectPropertyElementMain};
  Float64 rate = RATE;
  AudioObjectSetPropertyData(tap, &rate_address, 0, NULL, sizeof(rate), &rate); // the driver only offers 48 kHz; best effort
  UInt32 size = sizeof(rate);
  OSStatus status = AudioObjectGetPropertyData(tap, &rate_address, 0, NULL, &size, &rate);
  if (status != noErr || rate != RATE) fail("the CalmOS Phone driver is not running at 48 kHz", status);

  AudioDeviceIOProcID proc = NULL;
  status = AudioDeviceCreateIOProcID(tap, record, NULL, &proc);
  if (status != noErr) fail("could not open the CalmOS Phone driver", status);
  status = AudioDeviceStart(tap, proc);
  if (status != noErr) fail("could not start the CalmOS Phone driver", status);

  if (switch_uid) {
    ours = device_for(switch_uid, 1);
    switch_to_phone();
  }
  pthread_t watcher;
  pthread_create(&watcher, NULL, watch_stdin, NULL);
  pthread_detach(watcher);
  fprintf(stderr, "ready\n");

  // 10 ms a write: small enough to stay live, big enough not to wake CalmOS too often.
  const uint64_t chunk = (uint64_t)(RATE / 100);
  while (!quit) {
    uint64_t w = atomic_load_explicit(&written, memory_order_acquire);
    uint64_t s = atomic_load_explicit(&sent, memory_order_relaxed);
    if (w - s > MAX_QUEUED_FRAMES) s = w - MAX_QUEUED_FRAMES; // behind: the oldest only adds delay
    if (w - s < chunk) {
      usleep(2000);
      continue;
    }
    uint64_t frames = w - s;
    while (frames) {
      uint64_t at = s % RING_FRAMES;
      uint64_t run = frames < RING_FRAMES - at ? frames : RING_FRAMES - at;
      if (write_all(&ring[at * CHANNELS], (size_t)run * CHANNELS * sizeof(int16_t)) != 0) {
        quit = 1;
        break;
      }
      s += run;
      frames -= run;
    }
    atomic_store_explicit(&sent, s, memory_order_relaxed);
  }

  if (switch_uid) switch_back(before_output, before_alert);
  AudioDeviceStop(tap, proc);
  AudioDeviceDestroyIOProcID(tap, proc);
  return 0;
}
