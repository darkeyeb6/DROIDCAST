package com.droidcast.sender

import android.app.*
import android.content.Context
import android.content.Intent
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.Surface
import java.io.DataOutputStream
import java.net.ServerSocket
import java.net.Socket

class ScreenCastService : Service() {

    private val TAG = "ScreenCastService"
    private val PORT = 8080
    private val SERVICE_TYPE = "_droidcast._tcp"

    private var mediaProjection: MediaProjection? = null
    private var mediaCodec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private lateinit var nsdManager: NsdManager
    private var multicastLock: WifiManager.MulticastLock? = null
    
    private var serverSocket: ServerSocket? = null
    private var clientSocket: Socket? = null
    private var isStreaming = false

    override fun onCreate() {
        super.onCreate()
        nsdManager = getSystemService(Context.NSD_SERVICE) as NsdManager
        
        // Fix for Android dropping the mDNS broadcast
        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        multicastLock = wifiManager.createMulticastLock("droidcast_lock").apply {
            setReferenceCounted(true)
            acquire()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        startForeground(1, createNotification())

        registerService()

        val resultCode = intent?.getIntExtra("resultCode", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data = intent?.getParcelableExtra<Intent>("data")
        
        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = projectionManager.getMediaProjection(resultCode, data!!)

        startScreenCapture()
        startTcpServer()

        return START_STICKY
    }

    private fun startTcpServer() {
        Thread {
            try {
                serverSocket = ServerSocket(PORT)
                Log.d(TAG, "TCP Server started on port $PORT. Waiting for iPhone...")
                
                while (serverSocket?.isClosed == false) {
                    clientSocket = serverSocket?.accept()
                    Log.d(TAG, "iPhone connected!")
                    streamVideo(clientSocket!!)
                }
            } catch (e: Exception) {
                Log.e(TAG, "TCP Server error: ${e.message}")
            }
        }.start()
    }

    private fun startScreenCapture() {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1280, 720)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        format.setInteger(MediaFormat.KEY_BIT_RATE, 2_000_000) // 2 Mbps
        format.setInteger(MediaFormat.KEY_FRAME_RATE, 30)
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)

        mediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        mediaCodec?.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = mediaCodec?.createInputSurface()
        mediaCodec?.start()

        mediaProjection?.createVirtualDisplay(
            "DroidCastScreen",
            1280, 720, resources.displayMetrics.densityDpi,
            android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            inputSurface, null, null
        )
    }

    private fun streamVideo(socket: Socket) {
        isStreaming = true
        val outputStream = DataOutputStream(socket.getOutputStream())
        val bufferInfo = MediaCodec.BufferInfo()

        try {
            while (isStreaming) {
                val outputBufferId = mediaCodec?.dequeueOutputBuffer(bufferInfo, 10000) ?: -1
                if (outputBufferId != null && outputBufferId >= 0) {
                    val encodedData = mediaCodec?.getOutputBuffer(outputBufferId)
                    if (encodedData != null) {
                        // Convert ByteBuffer to ByteArray
                        val bytes = ByteArray(bufferInfo.size)
                        encodedData.position(bufferInfo.offset)
                        encodedData.get(bytes)
                        encodedData.position(bufferInfo.offset)

                        // Send length of the frame, then the frame itself
                        outputStream.writeInt(bufferInfo.size)
                        outputStream.write(bytes)
                        outputStream.flush()

                        mediaCodec?.releaseOutputBuffer(outputBufferId, false)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Streaming stopped: ${e.message}")
            isStreaming = false
        }
    }

    private fun registerService() {
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = "DroidCast"
            serviceType = SERVICE_TYPE
            port = PORT
        }
        
        nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) { Log.d(TAG, "mDNS Active: ${info.serviceName}") }
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) { Log.e(TAG, "mDNS Failed: $errorCode") }
            override fun onServiceUnregistered(arg0: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
        })
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val serviceChannel = NotificationChannel("ScreenCastChannel", "DroidCast Service", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(serviceChannel)
        }
    }

    private fun createNotification(): Notification {
        return Notification.Builder(this, "ScreenCastChannel")
            .setContentTitle("DroidCast Active")
            .setContentText("Waiting for iPhone connection...")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        isStreaming = false
        clientSocket?.close()
        serverSocket?.close()
        mediaCodec?.stop()
        mediaCodec?.release()
        mediaProjection?.stop()
        multicastLock?.release()
        nsdManager.unregisterService(null)
    }

    override fun onBind(intent: Intent?): IBinder? = null
}