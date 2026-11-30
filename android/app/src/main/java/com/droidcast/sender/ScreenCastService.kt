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
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.Surface

class ScreenCastService : Service() {

    private val TAG = "ScreenCastService"
    private val NOTIFICATION_ID = 1
    private val SERVICE_TYPE = "_droidcast._tcp"
    private val PORT = 8080

    private var mediaProjection: MediaProjection? = null
    private var mediaCodec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private lateinit var nsdManager: NsdManager

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        val notification = createNotification()
        startForeground(NOTIFICATION_ID, notification)

        nsdManager = getSystemService(Context.NSD_SERVICE) as NsdManager
        registerService()

        val resultCode = intent?.getIntExtra("resultCode", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data = intent?.getParcelableExtra<Intent>("data")
        
        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = projectionManager.getMediaProjection(resultCode, data!!)

        startScreenCapture()
        return START_STICKY
    }

    private fun startScreenCapture() {
        // 1. Set up MediaCodec for H.264 encoding
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1280, 720)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        format.setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000)
        format.setInteger(MediaFormat.KEY_FRAME_RATE, 30)
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)

        mediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        mediaCodec?.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = mediaCodec?.createInputSurface()
        mediaCodec?.start()

        // 2. Create a VirtualDisplay that mirrors the screen to the encoder's input surface
        mediaProjection?.createVirtualDisplay(
            "DroidCastScreen",
            1280, 720, resources.displayMetrics.densityDpi,
            android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            inputSurface, null, null
        )
        
        // Note: You would now have a thread that reads the encoded H.264 NAL units from MediaCodec's output buffers
        // and sends them over a TCP socket. That logic would go in a separate class.
        Log.d(TAG, "Screen capture and encoding started.")
    }

    private fun registerService() {
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = "DroidCast"
            serviceType = SERVICE_TYPE
            port = PORT
        }
        
        nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(NsdServiceInfo: NsdServiceInfo) {
                Log.d(TAG, "Service registered: ${NsdServiceInfo.serviceName}")
            }
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.e(TAG, "Registration failed: $errorCode")
            }
            override fun onServiceUnregistered(arg0: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        })
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val serviceChannel = NotificationChannel("ScreenCastChannel", "Screen Cast Service",
                NotificationManager.IMPORTANCE_DEFAULT)
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(serviceChannel)
        }
    }

    private fun createNotification(): Notification {
        return Notification.Builder(this, "ScreenCastChannel")
            .setContentTitle("DroidCast is Active")
            .setContentText("Your screen is being shared.")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        mediaCodec?.stop()
        mediaCodec?.release()
        mediaProjection?.stop()
        nsdManager.unregisterService(null) // Proper cleanup would be better
    }

    override fun onBind(intent: Intent?): IBinder? = null
}