# Universal Bi-Directional Cast & Wireless Desktop Engine: Developer Blueprint & Formula Book

> **Target:** Complete architectural specification, protocol state machines, and implementation formulas for building an Android app that functions as both a **Sender** and **Receiver** for **Google Cast** and **Miracast (Wi-Fi Display)**, with a specialized engine to project **PC Mode / Desktop Mode** wirelessly from USB 2.0 devices (e.g., Lenovo Tabs, Motorola devices) using `VirtualDisplay` and **Wireless Debugging (ADB loopback)**.

---

## 1. High-Level System Architecture

The engine is structured as a modular, bi-directional streaming pipeline. It decouples the display source (Device Screen, Virtual Desktop, or Network Stream) from the transport protocol (Cast V2, Wi-Fi Display RTSP/RTP).

```mermaid
flowchart TD
    subgraph Capture["1. Capture & Display Layer"]
        A1["Physical Screen (MediaProjection)"]
        A2["Virtual Desktop Display (DisplayManager / ADB app_process)"]
        A3["Lenovo PC Mode / AOSP Desktop Activity"]
        A3 --> A2
    end

    subgraph HardwareCodec["2. Hardware MediaCodec Layer"]
        B1["MediaCodec Encoder (H.264/H.265 / VP8 / Opus / AAC)"]
        B2["MediaCodec Decoder (Zero-copy SurfaceView / TextureView)"]
    end

    subgraph CoreEngine["3. Dual-Mode Protocol Matrix (C++ / Kotlin)"]
        direction TB
        subgraph SenderEngines["SENDER PIPELINE"]
            C1["Chromium media/cast Sender (Cast RTP + AES-128)"]
            C2["Miracast WFD Sender (RTSP M1-M7 + MPEG-TS RTP)"]
        end
        subgraph ReceiverEngines["RECEIVER PIPELINE"]
            D1["Cast Receiver Engine (mDNS + TLS 8009 + AES-128 Frame Reassembler)"]
            D2["Miracast WFD Receiver (Wi-Fi P2P GO + RTSP Server 7236 + TS Demux)"]
        end
    end

    subgraph Network["4. Network Transport"]
        E1["Wi-Fi Local Network (mDNS 5353 / TLS 8009 / UDP RTP)"]
        E2["Wi-Fi Direct P2P (SSDP / RTSP 7236 / UDP MPEG-TS)"]
    end

    A1 --> B1
    A2 --> B1
    B1 --> C1 --> E1
    B1 --> C2 --> E2

    E1 --> D1 --> B2
    E2 --> D2 --> B2
```

---

## 2. Module 1: The Bi-Directional Google Cast Stack

### 2.1 Cast Receiver Architecture (Reverse-Engineered Blueprint)
Based on the Chromium `media/cast` and `cast_channel` stack extracted from `CastReceiver.apk` and Google's `openscreen` project:

#### A. Discovery & Network Announcement
1. **Multicast Lock:** Android OS disables multicast packet reception by default. The service must hold:
   ```kotlin
   val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
   val multicastLock = wifiManager.createMulticastLock("CastEngineMulticastLock").apply {
       setReferenceCounted(true)
       acquire()
   }
   val wifiLock = wifiManager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "CastEngineWifiLock").apply {
       acquire()
   }
   ```
2. **mDNS Service Registration (`_googlecast._tcp.local`):**
   - **Port:** `8009`
   - **Service Name:** `CastReceiver-<UUID>`
   - **TXT Records:**
     - `md=Eureka Dongle` (or `Chromecast`)
     - `fn=My Wireless Display` (Friendly name displayed on sender)
     - `ve=02` (Cast protocol version 2)
     - `ca=4101` (Capabilities: bitmask for video out, audio out, screen mirroring)
     - `ic=/setup/icon.png`
     - `st=0` (Setup state: 0 = idle/ready)

#### B. TLS Control Channel & Protobuf Framing (Port 8009)
Every message over port 8009 is transmitted over TLS using a 4-byte big-endian length header followed by a Google Protobuf `CastMessage`:

```protobuf
syntax = "proto2";
package castchannel;

message CastMessage {
  enum ProtocolVersion { CASTV2_1_0 = 0; }
  required ProtocolVersion protocol_version = 1 [default = CASTV2_1_0];
  required string source_id = 2;
  required string destination_id = 3;
  required string namespace = 4;
  enum PayloadType { STRING = 0; BINARY = 1; }
  required PayloadType payload_type = 5 [default = STRING];
  optional string payload_utf8 = 6;
  optional bytes payload_binary = 7;
}
```

#### C. Control Protocol Flow (Handshake & Keepalive)
1. **Connection Handshake:**
   - **Sender:** `source_id: "sender-0"`, `destination_id: "receiver-0"`, namespace `urn:x-cast:com.google.cast.tp.connection`:
     ```json
     {"type": "CONNECT"}
     ```
   - **Receiver Response:**
     ```json
     {"type": "CONNECTED"}
     ```
2. **Heartbeat Protocol:**
   - Sent every 5 seconds under namespace `urn:x-cast:com.google.cast.tp.heartbeat`:
     ```json
     {"type": "PING"}  <--->  {"type": "PONG"}
     ```
3. **Session Status & Launch:**
   - Namespace `urn:x-cast:com.google.cast.receiver`:
     - Sender sends `{"type": "GET_STATUS", "requestId": 1}`.
     - Receiver returns `RECEIVER_STATUS` containing generated `sessionId` and `transportId`.

#### D. Stream Negotiation (OFFER / ANSWER)
Under namespace `urn:x-cast:com.google.cast.webrtc` (Screen Cast):
1. **Sender sends `OFFER`:**
   ```json
   {
     "type": "OFFER",
     "requestId": 100,
     "supportedStreams": [
       {
         "index": 0,
         "type": "video_source",
         "codecName": "h264",
         "rtpPayloadType": 96,
         "ssrc": 12345678,
         "targetDelay": 120,
         "aesKey": "7a9b0c2d3e4f5a6b7c8d9e0f1a2b3c4d",
         "aesIvMask": "1234567890abcdef1234567890abcdef",
         "resolutions": [{"width": 1920, "height": 1080}]
       },
       {
         "index": 1,
         "type": "audio_source",
         "codecName": "opus",
         "rtpPayloadType": 97,
         "ssrc": 87654321,
         "sampleRate": 48000,
         "channels": 2,
         "aesKey": "a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6",
         "aesIvMask": "fedcba0987654321fedcba0987654321"
       }
     ]
   }
   ```
2. **Receiver replies with `ANSWER`:**
   ```json
   {
     "type": "ANSWER",
     "requestId": 100,
     "response": {
       "udpPort": 23456,
       "sendIndexes": [0, 1],
       "ssrcs": [12345678, 87654321]
     }
   }
   ```

#### E. Decryption & RTP Frame Reassembly
- Packets arrive over UDP port `23456`.
- **Decryption:** The payload of each RTP packet is decrypted using AES-128 (CTR or CBC mode depending on flag) using `aesKey` and `aesIvMask ^ (frame_id << 32)`.
- **Framer (`framer.cc`):** Collects RTP fragments with identical timestamp and sequence indices until a complete video NAL frame is reassembled.
- **RTCP Feedback (`rtcp.cc`):** Receiver continuously sends RTCP packets back to sender containing frame acknowledgments (ACK) and negative acknowledgments (NACK) for lost packets.

---

### 2.2 Cast Sender Architecture
To make the Android device act as a Cast Sender:
1. Discover remote TVs via mDNS query for `_googlecast._tcp.local`.
2. Connect to the TV's TLS port 8009, send `{"type": "CONNECT"}`.
3. Launch mirroring app ID: `00000000` (Default Media / Screen Mirroring).
4. Generate a secure random 128-bit `aesKey` and `aesIvMask`.
5. Send `OFFER` with the local video format (1080p, H.264 Baseline/Main profile).
6. Capture screen via `MediaProjection`, encode frames with `MediaCodec` in byte-stream format, encrypt packets with `aesKey`, and stream RTP over UDP to the receiver's returned port.

---

## 3. Module 2: The Bi-Directional Miracast (Wi-Fi Display) Stack

Miracast is governed by the Wi-Fi Alliance Wi-Fi Display (WFD) specification. Unlike Chromecast (which runs over an existing routed IP network), Miracast operates over **Wi-Fi Direct (P2P)**.

```mermaid
sequenceDiagram
    participant Sender as Miracast Sender (Source)
    participant Receiver as Miracast Receiver (Sink)

    Note over Sender,Receiver: 1. Wi-Fi P2P Pairing & Group Formation
    Sender->>Receiver: Wi-Fi P2P Probe Request (WFD IE)
    Receiver-->>Sender: Wi-Fi P2P Probe Response (WFD IE)
    Sender->>Receiver: P2P Group Owner (GO) Negotiation
    Note over Sender,Receiver: DHCP Server assigns IP (e.g. 192.168.49.x)

    Note over Sender,Receiver: 2. RTSP Control Handshake (TCP 7236)
    Sender->>Receiver: RTSP M1: OPTIONS *
    Receiver-->>Sender: RTSP 200 OK (Supported methods: org.wfa.wfd1.0)
    Receiver->>Sender: RTSP M2: OPTIONS *
    Sender-->>Receiver: RTSP 200 OK
    Receiver->>Sender: RTSP M3: GET_PARAMETER (wfd_video_formats, audio...)
    Sender-->>Receiver: RTSP 200 OK (Supported codecs, resolutions)
    Receiver->>Sender: RTSP M4: SET_PARAMETER (Selected wfd_video_formats)
    Sender-->>Receiver: RTSP 200 OK
    Receiver->>Sender: RTSP M5: SET_PARAMETER (wfd_trigger_method: SETUP)
    Sender-->>Receiver: RTSP 200 OK
    Sender->>Receiver: RTSP M6: SETUP (server_port, transport: RTP/AVP/UDP)
    Receiver-->>Sender: RTSP 200 OK (client_port)
    Sender->>Receiver: RTSP M7: PLAY
    Receiver-->>Sender: RTSP 200 OK

    Note over Sender,Receiver: 3. Media Streaming (UDP RTP)
    Sender->>Receiver: MPEG2-TS / PES / H.264 Elementary Stream over UDP RTP
```

### 3.1 Wi-Fi P2P Layer (`WifiP2pManager`)
- **Miracast Source (Sender):** Broadcasts WFD Information Elements (IE):
  - Device Info: Source (`0x00`), Content Protection (HDCP `0x01` or `0x00`), RTSP Port `7236`.
- **Miracast Sink (Receiver):** Broadcasts WFD IE as Primary Sink (`0x01`), RTSP Port `7236`.
- Once connected, one device acts as P2P Group Owner (running a local DHCP server on `192.168.49.1`), and the other joins as client.

### 3.2 RTSP M1–M7 Protocol Engine (TCP Port 7236)
The RTSP state machine on port 7236 negotiates H.264 profile, resolution, frame rate, and audio:

```text
M3 Request (Sink -> Source):
GET_PARAMETER rtsp://localhost/wfd1.0 RTSP/1.0
CSeq: 1
Content-Type: text/parameters
Content-Length: 68

wfd_video_formats
wfd_audio_codecs
wfd_client_rtpports
wfd_uibc_capability

M3 Response (Source -> Sink):
RTSP/1.0 200 OK
CSeq: 1
Content-Type: text/parameters
Content-Length: 215

wfd_video_formats: 00 00 02 02 00000080 00000000 00000000 00 0000 0000 00 none none
wfd_audio_codecs: AAC 00000001 00
wfd_client_rtpports: RTP/AVP/UDP;unicast 19000 0 mode=play
```

### 3.3 Media Transport: MPEG2-TS over RTP
- Video (H.264 Annex-B with SPS/PPS) and Audio (AAC ADTS) are multiplexed into **188-byte MPEG-2 Transport Stream (MPEG-TS)** packets.
- Exactly 7 MPEG-TS packets ($7 \times 188 = 1316$ bytes) are packed into each standard RTP UDP packet to keep payload within standard 1500-byte Ethernet MTU:
  $$\text{Payload Size} = 1316\text{ bytes} + 12\text{ bytes (RTP Header)} = 1328\text{ bytes}$$

---

## 4. Module 3: Wireless Desktop / PC Mode Projection (No DP Alt Mode / USB 2.0 Workaround)

### 4.1 The Problem
Many tablets (such as Lenovo Tab series) and phones (such as Motorola Edge models with USB 2.0 ports) lack DisplayPort Alternate Mode (DP Alt Mode) hardware wiring on their USB-C pins. Consequently, wired Type-C-to-HDMI cables cannot transmit video.

However, the operating system (Lenovo ZUI "PC Mode", Motorola "Ready For", Samsung DeX, or Android AOSP Desktop Mode) **does not require physical HDMI**. The desktop interface is simply an Android display surface managed by Android's `DisplayManager`.

### 4.2 The Solution: VirtualDisplay & Wireless Debugging / Shizuku Bridge

To capture and stream a desktop mode display without physical display hardware, we use a hybrid architecture:

```mermaid
flowchart LR
    subgraph Host["Android Device (Lenovo / Motorola)"]
        subgraph ADBDaemon["Privileged Execution (Wireless Debugging / Shizuku / app_process)"]
            P1["cmd display create-virtual-display\nor DisplayManager.createVirtualDisplay"]
            P2["Launch Desktop Launcher on Virtual Display ID"]
            P3["scrcpy / screenrecord engine (UID 2000 / Shell)"]
        end

        subgraph AppProcess["Universal Cast Engine (Standard App)"]
            A1["Virtual Display Texture / Surface"]
            A2["Hardware MediaCodec H.264 Encoder"]
            A3["Cast / Miracast Sender Stack"]
        end
    end

    subgraph Target["Wireless TV / Display"]
        TV["Chromecast / Miracast TV Receiver"]
    end

    P1 --> A1
    P2 --> P1
    A1 --> A2 --> A3
    A3 -->|Wi-Fi 5GHz / UDP| TV
```

#### Step 1: Initiating Wireless Debugging Loopback
Android 11+ supports on-device **Wireless Debugging** (`ADB over Wi-Fi` on localhost):
1. App uses mDNS to discover `_adb-tls-pairing._tcp` and `_adb-tls-connect._tcp` on `127.0.0.1`.
2. User enters pairing code once (or authorizes via **Shizuku** API).
3. The app establishes a local loopback ADB connection (`127.0.0.1:<port>`).

#### Step 2: Enabling Force Desktop Mode
Via the ADB connection, run:
```bash
# Force Android to enable multi-display desktop mode on secondary displays
settings put global force_desktop_mode_on_external_displays 1

# Enable freeform window management
settings put global enable_freeform_support 1

# On Lenovo tablets specifically (Lenovo PC Mode / Work Mode):
settings put system lenovo_pc_mode 1
```

#### Step 3: Creating the Dedicated Secondary Virtual Display
The app creates a dedicated `VirtualDisplay` associated with an encoder `Surface`:
```kotlin
val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager

// Configure MediaCodec encoder surface
val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1920, 1080).apply {
    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
    setInteger(MediaFormat.KEY_BIT_RATE, 10_000_000) // 10 Mbps
    setInteger(MediaFormat.KEY_FRAME_RATE, 60)
    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1) // 1s keyframe interval
}
val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
val inputSurface = encoder.createInputSurface()
encoder.start()

// Create VirtualDisplay targeted to the encoder surface
val virtualDisplay = displayManager.createVirtualDisplay(
    "DesktopScreenCast",
    1920, 1080, 240, // 1080p @ 240 DPI
    inputSurface,
    DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or 
    DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
)
```

#### Step 4: Spawning the Desktop Activity onto the Virtual Display
Once the virtual display ID is created (e.g., `displayId = 2`):
```kotlin
val options = ActivityOptions.makeBasic().apply {
    launchDisplayId = virtualDisplay.display.displayId
}

// Launch secondary desktop launcher / home app
val intent = Intent(Intent.ACTION_MAIN).apply {
    addCategory(Intent.CATEGORY_SECONDARY_HOME)
    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
}
context.startActivity(intent, options.toBundle())
```
If launching manufacturer-specific desktop interfaces:
- **Lenovo Work Mode:** Launch `com.lenovo.ideadesktop` or `com.zui.desktop` onto `launchDisplayId`.
- **Motorola Ready For:** Launch `com.motorola.mobiledesktop` onto `launchDisplayId`.
- **AOSP Generic Desktop:** Launch secondary home or any task-management launcher (e.g. Lawnchair, Taskbar) directly into the virtual display.

#### Step 5: Streaming the Virtual Display to the TV
The `inputSurface` of `MediaCodec` automatically captures all rendering produced by the desktop activity on that virtual display. The encoded NAL units from `MediaCodec` are routed directly to:
- **The Miracast Sender Stack** (if streaming to a Miracast TV)
- **The Chromecast Sender Stack** (if streaming to a Google TV / Chromecast)

#### Step 6: Reverse HID Control (Mouse & Keyboard from TV)
If the TV supports UIBC (User Input Back Channel in Miracast) or if a Bluetooth mouse/keyboard is connected:
- Input events received over the network are injected into the specific virtual display using ADB:
  ```bash
  # Inject mouse click specifically to display ID 2:
  input -d 2 tap <x> <y>
  # Inject keycode to display ID 2:
  input -d 2 keyevent <KEYCODE>
  ```

---

## 5. Live-Coding Plan & Implementation Steps

Here is the exact step-by-step roadmap for developing this application from scratch:

```mermaid
gantt
    title Implementation Phases
    dateFormat  X
    axisFormat  Day %d

    section Phase 1: Native Core & Discovery
    JNI Wrapper & Chromium openscreen port     :active, 0, 4
    mDNS & SSDP Discovery Service (Dual Mode)  : 3, 7

    section Phase 2: Cast Stack
    Cast V2 Protobuf & TLS 8009 Engine        : 6, 11
    Cast RTP/AES-128 Encryption & Framing      : 10, 15

    section Phase 3: Miracast Stack
    Wi-Fi P2P Group Owner & Client Manager     : 13, 17
    RTSP M1-M7 State Machine & MPEG-TS Muxer   : 16, 21

    section Phase 4: Hardware Codecs
    MediaCodec Zero-Copy Surface Pipeline      : 19, 24
    Latency Tuning & Dynamic Bitrate Logic     : 23, 27

    section Phase 5: Wireless Desktop Engine
    Shizuku & ADB Loopback Integration         : 25, 29
    VirtualDisplay & Secondary Home Launch     : 28, 32
    Reverse UIBC / Input Injection             : 31, 35
```

---

## 6. Concrete Implementation Code Formulations

### 6.1 MediaCodec Hardware Encoding Pipeline (Zero-Copy)

```kotlin
class HardwareVideoEncoder(
    private val width: Int = 1920,
    private val height: Int = 1080,
    private val bitRate: Int = 8_000_000,
    private val fps: Int = 60,
    private val onNalUnit: (ByteArray, Long, Boolean) -> Unit
) {
    private var encoder: MediaCodec? = null
    var inputSurface: Surface? = null
        private set

    fun start() {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1) // Force IDR every second
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
            // Low-latency encoder profile
            setInteger(MediaFormat.KEY_LATENCY, 0)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
        }

        encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
            configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = createInputSurface()
            setCallback(object : MediaCodec.Callback() {
                override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {}

                override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                    val buffer = codec.getOutputBuffer(index) ?: return
                    val data = ByteArray(info.size)
                    buffer.position(info.offset)
                    buffer.get(data)

                    val isKeyFrame = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                    onNalUnit(data, info.presentationTimeUs, isKeyFrame)

                    codec.releaseOutputBuffer(index, false)
                }

                override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
                    e.printStackTrace()
                }

                override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {}
            })
            start()
        }
    }

    fun stop() {
        encoder?.stop()
        encoder?.release()
        inputSurface?.release()
    }
}
```

### 6.2 Cast Transport Cryptography (AES-128-CBC / CTR)

```cpp
#include <openssl/evp.h>
#include <openssl/aes.h>
#include <vector>
#include <cstdint>

class CastTransportEncryption {
public:
    CastTransportEncryption(const std::vector<uint8_t>& aes_key, const std::vector<uint8_t>& iv_mask)
        : key_(aes_key), iv_mask_(iv_mask) {}

    // Encrypts Cast RTP payload in-place
    bool EncryptPayload(uint32_t frame_id, uint8_t* payload, size_t size) {
        std::vector<uint8_t> iv = iv_mask_;
        // Cast protocol mixes frame_id into highest 4 bytes of IV
        iv[0] ^= (frame_id >> 24) & 0xFF;
        iv[1] ^= (frame_id >> 16) & 0xFF;
        iv[2] ^= (frame_id >> 8) & 0xFF;
        iv[3] ^= frame_id & 0xFF;

        EVP_CIPHER_CTX* ctx = EVP_CIPHER_CTX_new();
        EVP_EncryptInit_ex(ctx, EVP_aes_128_ctr(), nullptr, key_.data(), iv.data());

        int out_len = 0;
        EVP_EncryptUpdate(ctx, payload, &out_len, payload, size);
        EVP_CIPHER_CTX_free(ctx);
        return true;
    }

    // Decrypts received Cast RTP payload
    bool DecryptPayload(uint32_t frame_id, uint8_t* payload, size_t size) {
        // In AES-CTR mode, decryption is identical to encryption
        return EncryptPayload(frame_id, payload, size);
    }

private:
    std::vector<uint8_t> key_;
    std::vector<uint8_t> iv_mask_;
};
```

---

## 7. Latency Optimization & Production Tuning

To achieve sub-70ms glass-to-glass latency over Wi-Fi:

| Parameter | Configuration | Technical Rationale |
| :--- | :--- | :--- |
| **Wi-Fi Band** | 5 GHz (802.11ac / Wi-Fi 6) | Eliminates 2.4 GHz Bluetooth coexistence interference and packet jitter. |
| **Bitrate Mode** | `BITRATE_MODE_CBR` (6–10 Mbps) | Variable Bitrate (VBR) creates sudden frame size spikes that cause Wi-Fi packet drops. |
| **GOP (Keyframe Interval)**| `KEY_I_FRAME_INTERVAL = 1` | Guarantees recovery within 1 second if a network packet drop occurs. |
| **Intra-Refresh** | Periodic Intra Refresh (PIR) | Spreads intra-coded macroblocks across multiple frames instead of sending massive single I-frames. |
| **Socket Buffer** | `SO_RCVBUF` / `SO_SNDBUF` = 1MB | Prevents kernel UDP socket buffer overflow during 60 FPS 1080p bursts. |
| **Zero-Copy Pipeline** | Surface-to-Surface | Never copy pixels through Java heap or byte arrays; encode directly from `MediaCodec` input surface and render directly to receiver `SurfaceHolder`. |
