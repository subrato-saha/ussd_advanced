package com.phan_tech.ussd_advanced

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.BasicMessageChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.StringCodec

/**
 * Flutter bridge for the legacy and multi-step USSD APIs.
 *
 * The public method/channel names are kept compatible with lib/ussd_advanced.dart.
 */
class UssdAdvancedPlugin : FlutterPlugin, MethodChannel.MethodCallHandler,
    ActivityAware, BasicMessageChannel.MessageHandler<String?> {

    private lateinit var methodChannel: MethodChannel
    private lateinit var messageChannel: BasicMessageChannel<String?>
    private var applicationContext: Context? = null
    private var activity: Activity? = null
    private var currentEvent: AccessibilityEvent? = null

    private val ussdApi: USSDApi = USSDController

    private val simSlotExtras = arrayOf(
        "extra_asus_dial_use_dualsim",
        "com.android.phone.extra.slot",
        "slot", "simslot", "sim_slot", "subscription", "Subscription",
        "phone", "com.android.phone.DialingMode", "simSlot", "slot_id",
        "simId", "simnum", "phone_type", "slotId", "slotIdx"
    )

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        applicationContext = binding.applicationContext
        methodChannel = MethodChannel(
            binding.binaryMessenger,
            "method.com.phan_tech/ussd_advanced"
        )
        methodChannel.setMethodCallHandler(this)
        messageChannel = BasicMessageChannel(
            binding.binaryMessenger,
            "message.com.phan_tech/ussd_advanced",
            StringCodec.INSTANCE
        )
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        methodChannel.setMethodCallHandler(null)
        messageChannel.setMessageHandler(null)
        currentEvent?.recycle()
        currentEvent = null
        applicationContext = null
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        activity = binding.activity
    }

    override fun onDetachedFromActivityForConfigChanges() {
        activity = null
    }

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) {
        activity = binding.activity
    }

    override fun onDetachedFromActivity() {
        activity = null
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "hasPermissions" -> result.success(hasRequiredAccess())
            "requestPermissions" -> {
                requestRequiredAccess()
                result.success(null)
            }
            "sendUssd" -> {
                val args = readRequestArgs(call, result) ?: return
                try {
                    launchDialerUssd(args.first, args.second)
                    result.success(null)
                } catch (e: Exception) {
                    result.error("ussd_launch_failed", e.message, null)
                }
            }
            "sendAdvancedUssd" -> {
                val args = readRequestArgs(call, result) ?: return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    sendSingleSession(args.first, args.second, result)
                } else {
                    try {
                        launchDialerUssd(args.first, args.second)
                        result.success(null)
                    } catch (e: Exception) {
                        result.error("ussd_launch_failed", e.message, null)
                    }
                }
            }
            "multisessionUssd" -> {
                val args = readRequestArgs(call, result) ?: return
                if (!hasRequiredAccess()) {
                    requestRequiredAccess()
                    result.success(null)
                } else {
                    startMultiSession(args.first, args.second, result)
                }
            }
            "multisessionUssdCancel" -> {
                try {
                    currentEvent?.let { ussdApi.cancel2(it) } ?: ussdApi.cancel()
                    messageChannel.setMessageHandler(null)
                    result.success(null)
                } catch (e: Exception) {
                    result.error("ussd_cancel_failed", e.message, null)
                }
            }
            else -> result.notImplemented()
        }
    }

    private fun readRequestArgs(call: MethodCall, result: MethodChannel.Result): Pair<String, Int>? {
        val code = call.argument<String>("code")
        val subscriptionId = call.argument<Int>("subscriptionId") ?: 1
        if (code.isNullOrBlank()) {
            result.error("invalid_arguments", "`code` must be a non-empty String", null)
            return null
        }
        if (subscriptionId < -1) {
            result.error("invalid_arguments", "`subscriptionId` must be >= -1", null)
            return null
        }
        return Pair(code, subscriptionId)
    }

    private fun hasRequiredAccess(): Boolean {
        val context = applicationContext ?: return false
        val phonePermission = ContextCompat.checkSelfPermission(
            context, Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED
        val statePermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.READ_PHONE_STATE
            ) == PackageManager.PERMISSION_GRANTED
        return phonePermission && statePermission && isAccessibilityServiceEnabled(context)
    }

    private fun requestRequiredAccess() {
        val context = applicationContext ?: return
        if (!isAccessibilityServiceEnabled(context)) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }

        val currentActivity = activity ?: return
        val permissions = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE)
            != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.CALL_PHONE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.READ_PHONE_STATE)
        }
        if (permissions.isNotEmpty()) {
            ActivityCompat.requestPermissions(currentActivity, permissions.toTypedArray(), 2)
        }
    }

    private fun isAccessibilityServiceEnabled(context: Context): Boolean {
        val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            ?: return false
        val serviceName = "com.phan_tech.ussd_advanced.USSDServiceKT"
        return manager.getEnabledAccessibilityServiceList(AccessibilityEvent.TYPES_ALL_MASK)
            .any { it.id.contains(serviceName) }
    }

    private fun launchDialerUssd(code: String, subscriptionId: Int) {
        val context = applicationContext ?: throw IllegalStateException("Plugin is not attached")
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE)
            != PackageManager.PERMISSION_GRANTED) {
            requestRequiredAccess()
            throw SecurityException("CALL_PHONE permission is not granted")
        }

        val encodedCode = code.replace("#", "%23")
        val uri = Uri.parse(if (encodedCode.startsWith("tel:")) encodedCode else "tel:$encodedCode")
        val intent = Intent(Intent.ACTION_CALL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        if (subscriptionId != -1) {
            val slot = (subscriptionId - 1).coerceAtLeast(0)
            intent.putExtra("com.android.phone.force.slot", true)
            intent.putExtra("Cdma_Supp", true)
            simSlotExtras.forEach { intent.putExtra(it, slot) }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
                    == PackageManager.PERMISSION_GRANTED) {
                    val telecom = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                    val accounts = telecom?.callCapablePhoneAccounts
                    if (accounts != null && slot < accounts.size) {
                        intent.putExtra("android.telecom.extra.PHONE_ACCOUNT_HANDLE", accounts[slot])
                    }
                }
            }
        }
        context.startActivity(intent)
    }

    private fun sendSingleSession(code: String, subscriptionId: Int, result: MethodChannel.Result) {
        val context = applicationContext ?: run {
            result.error("plugin_detached", "Plugin is not attached", null)
            return
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE)
            != PackageManager.PERMISSION_GRANTED) {
            requestRequiredAccess()
            result.error("permission_denied", "CALL_PHONE permission is not granted", null)
            return
        }

        try {
            val baseManager = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            val manager = if (subscriptionId == -1) baseManager
                else baseManager.createForSubscriptionId(subscriptionId)
            val callback = object : TelephonyManager.UssdResponseCallback() {
                override fun onReceiveUssdResponse(
                    telephonyManager: TelephonyManager,
                    request: String,
                    response: CharSequence
                ) {
                    result.success(response.toString())
                }

                override fun onReceiveUssdResponseFailed(
                    telephonyManager: TelephonyManager,
                    request: String,
                    failureCode: Int
                ) {
                    result.error("ussd_request_failed", "USSD request failed: $failureCode", null)
                }
            }
            manager.sendUssdRequest(code, callback, Handler(Looper.getMainLooper()))
        } catch (e: Exception) {
            result.error("ussd_request_failed", e.message, null)
        }
    }

    private fun startMultiSession(code: String, subscriptionId: Int, result: MethodChannel.Result) {
        val currentActivity = activity
        if (currentActivity == null) {
            result.error("activity_unavailable", "An attached Activity is required for USSD", null)
            return
        }
        val slot = if (subscriptionId == -1) 0 else (subscriptionId - 1).coerceAtLeast(0)

        ussdApi.callUSSDInvoke(
            currentActivity,
            code,
            slot,
            object : USSDController.CallbackInvoke {
                override fun responseInvoke(event: AccessibilityEvent) {
                    currentEvent?.recycle()
                    currentEvent = AccessibilityEvent.obtain(event)
                    messageChannel.setMessageHandler(this@UssdAdvancedPlugin)
                    val response = event.text.joinToString("\n") { it.toString() }
                    result.success(response)
                }

                override fun over(message: String) {
                    messageChannel.send(message)
                    result.success(message)
                    messageChannel.setMessageHandler(null)
                    currentEvent?.recycle()
                    currentEvent = null
                }
            }
        )
    }

    override fun onMessage(
        message: String?,
        reply: BasicMessageChannel.Reply<String?>
    ) {
        val event = currentEvent
        if (message == null || event == null) {
            reply.reply(null)
            return
        }
        ussdApi.send2(message, event) { updatedEvent ->
            currentEvent?.recycle()
            currentEvent = AccessibilityEvent.obtain(updatedEvent)
            val response = updatedEvent.text.firstOrNull()?.toString()
            reply.reply(response)
        }
    }
}
