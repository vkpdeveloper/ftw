// calmos-mic-feed: plays the phone's mic into the CalmOS Phone Mic driver.
//
//   calmos-mic-feed <device UID>      (CalmOS passes CalmOSPhoneMic_2_UID)
//
// stdin carries the phone's audio as CalmOS receives it over the link: 48 kHz,
// mono, signed 16-bit little-endian PCM. The helper opens the driver's hidden
// "CalmOS Phone Mic Feed" output by its UID, plays the audio into it, and the
// driver hands the same samples to every app recording from "CalmOS Phone
// Mic". It prints "ready" once the device is playing, exits 0 when stdin
// closes, and prints the problem on stderr and exits 1 otherwise.
//
// Latency matters more than gaps here: the helper keeps about 20 ms queued,
// waits for that much again after running dry, and drops audio older than
// 120 ms rather than fall behind the speaker.
//
// A later "CalmOS Phone" output (computer audio to the phone) would be the
// mirror of this: a helper that records from that driver's hidden input and
// writes PCM to stdout for CalmOS to stream to the phone.
#include <CoreAudio/CoreAudio.h>
#include <CoreFoundation/CoreFoundation.h>
#include <math.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#define IN_RATE 48000.0
#define RING_FRAMES 32768 // a power of two, about 0.7 s at 48 kHz

static float ring[RING_FRAMES];
static _Atomic uint64_t written; // frames the reader has put in, ever
static _Atomic uint64_t played;  // frames the IOProc has taken, ever
static uint32_t prime_frames, max_frames;
static int priming = 1;

static void fail(const char *what, OSStatus status) {
  fprintf(stderr, "calmos-mic-feed: %s (%d)\n", what, (int)status);
  exit(1);
}

static OSStatus play(AudioObjectID device, const AudioTimeStamp *now, const AudioBufferList *in,
                     const AudioTimeStamp *in_time, AudioBufferList *out, const AudioTimeStamp *out_time,
                     void *context) {
  (void)device; (void)now; (void)in; (void)in_time; (void)out_time; (void)context;
  uint64_t w = atomic_load_explicit(&written, memory_order_acquire);
  uint64_t r = atomic_load_explicit(&played, memory_order_relaxed);
  uint64_t queued = w - r;
  if (queued > max_frames) { r = w - prime_frames; queued = prime_frames; }
  if (priming && queued >= prime_frames) priming = 0;

  for (UInt32 b = 0; b < out->mNumberBuffers; b++) {
    AudioBuffer *buf = &out->mBuffers[b];
    UInt32 channels = buf->mNumberChannels ? buf->mNumberChannels : 1;
    UInt32 frames = buf->mDataByteSize / (channels * sizeof(float));
    float *dst = buf->mData;
    uint64_t rr = r;
    for (UInt32 f = 0; f < frames; f++) {
      float s = 0;
      if (!priming && rr < w) s = ring[rr++ % RING_FRAMES];
      for (UInt32 c = 0; c < channels; c++) *dst++ = s; // the phone sends mono: same sample on every channel
    }
    if (b + 1 == out->mNumberBuffers) {
      if (!priming && rr == w && frames) priming = 1; // ran dry: wait for a little to build up again
      r = rr;
    }
  }
  atomic_store_explicit(&played, r, memory_order_release);
  return noErr;
}

static AudioObjectID find_device(const char *uid) {
  CFStringRef name = CFStringCreateWithCString(NULL, uid, kCFStringEncodingUTF8);
  AudioObjectID device = kAudioObjectUnknown;
  UInt32 size = sizeof(device);
  AudioObjectPropertyAddress address = {kAudioHardwarePropertyTranslateUIDToDevice,
                                        kAudioObjectPropertyScopeGlobal, kAudioObjectPropertyElementMain};
  OSStatus status = AudioObjectGetPropertyData(kAudioObjectSystemObject, &address, sizeof(name), &name, &size, &device);
  CFRelease(name);
  if (status != noErr) fail("could not look up the CalmOS Phone Mic driver", status);
  if (device == kAudioObjectUnknown) fail("the CalmOS Phone Mic driver is not installed", 0);
  return device;
}

static Float64 use_rate(AudioObjectID device) {
  AudioObjectPropertyAddress address = {kAudioDevicePropertyNominalSampleRate, kAudioObjectPropertyScopeGlobal,
                                        kAudioObjectPropertyElementMain};
  Float64 rate = IN_RATE;
  AudioObjectSetPropertyData(device, &address, 0, NULL, sizeof(rate), &rate); // the driver only offers 48 kHz; best effort
  UInt32 size = sizeof(rate);
  OSStatus status = AudioObjectGetPropertyData(device, &address, 0, NULL, &size, &rate);
  if (status != noErr || rate <= 0) fail("could not read the device's sample rate", status);
  return rate;
}

int main(int argc, char **argv) {
  if (argc != 2) { fprintf(stderr, "usage: calmos-mic-feed <device UID>\n"); return 2; }
  signal(SIGPIPE, SIG_IGN);

  AudioObjectID device = find_device(argv[1]);
  Float64 rate = use_rate(device);
  prime_frames = (uint32_t)(rate * 0.020);
  max_frames = (uint32_t)(rate * 0.120);

  AudioDeviceIOProcID proc = NULL;
  OSStatus status = AudioDeviceCreateIOProcID(device, play, NULL, &proc);
  if (status != noErr) fail("could not open the CalmOS Phone Mic driver", status);
  status = AudioDeviceStart(device, proc);
  if (status != noErr) fail("could not start the CalmOS Phone Mic driver", status);
  printf("ready\n");
  fflush(stdout);

  // 48 kHz in; the device rate is 48 kHz too unless something changed it, else resample linearly.
  double step = IN_RATE / rate, pos = 0;
  float last = 0;
  int16_t in[960];
  uint8_t carry = 0, have_carry = 0;
  for (;;) {
    uint8_t *bytes = (uint8_t *)in;
    size_t start = 0;
    if (have_carry) { bytes[0] = carry; start = 1; have_carry = 0; }
    ssize_t n = read(STDIN_FILENO, bytes + start, sizeof(in) - start);
    if (n <= 0) break;
    size_t total = start + (size_t)n;
    if (total & 1) { carry = bytes[total - 1]; have_carry = 1; total--; }
    size_t count = total / 2;

    uint64_t w = atomic_load_explicit(&written, memory_order_relaxed);
    uint64_t r = atomic_load_explicit(&played, memory_order_acquire);
    for (size_t i = 0; i < count; i++) {
      float s = (float)(int16_t)CFSwapInt16LittleToHost((uint16_t)in[i]) / 32768.0f;
      // pos runs over [0, 1) between the previous sample and this one.
      while (pos < 1.0) {
        if (w - r >= RING_FRAMES) break; // full: the IOProc drops the oldest on its next call
        ring[w++ % RING_FRAMES] = last + (s - last) * (float)pos;
        pos += step;
      }
      pos -= 1.0;
      if (pos < 0) pos = 0;
      last = s;
    }
    atomic_store_explicit(&written, w, memory_order_release);
  }

  AudioDeviceStop(device, proc);
  AudioDeviceDestroyIOProcID(device, proc);
  return 0;
}
