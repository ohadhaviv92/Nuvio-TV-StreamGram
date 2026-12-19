package com.nuvio.tv.streamgram

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import kotlinx.coroutines.*
import org.json.JSONObject

/** Remote-friendly controls; account sessions never leave the app's private storage. */
class StreamGramActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var status: TextView
    private lateinit var detail: LinearLayout
    private lateinit var accounts: LinearLayout
    private lateinit var enableButton: Button
    private var authPoll: Job? = null
    private var pairTimer: Job? = null
    private var accountSignature = ""
    private var busy = false
    private var attemptId = ""
    private var qrToken = ""
    private var lastPhase = ""
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        StreamGramHost.init(this)
        window.decorView.setBackgroundColor(Color.rgb(20,20,20))
        val root = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(40),dp(24),dp(40),dp(24)) }
        root.addView(label("StreamGram", 30).apply { setTypeface(null, Typeface.BOLD) })
        status = label("StreamGram is stopped", 18)
        root.addView(status)
        val columns = LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
        root.addView(columns, LinearLayout.LayoutParams(-1,0,1f))
        val menuScroll = ScrollView(this)
        columns.addView(menuScroll, LinearLayout.LayoutParams(0,-1,1f))
        val menu = LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;setPadding(0,dp(12),dp(24),0)}
        menuScroll.addView(menu)
        val detailScroll = ScrollView(this)
        columns.addView(detailScroll, LinearLayout.LayoutParams(0,-1,1f))
        detail = LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;setPadding(dp(12),dp(12),0,0)}
        detailScroll.addView(detail)
        enableButton = button(menu, if(StreamGramHost.enabled) "Disable StreamGram" else "Enable StreamGram") {
            StreamGramHost.setEnabled(!StreamGramHost.enabled)
            enableButton.text=if(StreamGramHost.enabled) "Disable StreamGram" else "Enable StreamGram"
            resetDetail()
        }
        button(menu,"Setup with phone · QR") { openSetup() }
        button(menu,"Connect Telegram · QR") { telegramQr() }
        button(menu,"Connect Telegram · phone/code") { phoneLogin() }
        button(menu,"Unlock with admin password") { adminLogin() }
        button(menu,"Restart StreamGram") { resetDetail(); StreamGramHost.restart() }
        menu.addView(label("Telegram accounts",20))
        accounts=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL}
        menu.addView(accounts)
        button(menu,"Back to Nuvio") { finish() }
        setContentView(root)
        enableButton.requestFocus()
        detail.addView(label("Enable StreamGram, then scan the setup QR with a phone on the same Wi-Fi. After setup, connect Telegram here on the TV.",20))
        scope.launch {
            StreamGramHost.state.collect { state ->
                val phase=state.optString("phase","stopped")
                val statusSignature=phase + state.optString("manifestUrl", "")
                if (statusSignature != lastPhase) {
                    lastPhase=statusSignature
                    status.text=when(phase) {
                        "running" -> "StreamGram is running · ${if(StreamGramHost.manifest.value!=null) "addon connected" else "connect a Telegram account"}"
                        "starting" -> "Starting StreamGram… First launch may take a minute."
                        "failed" -> state.optString("error","StreamGram stopped. Select Restart StreamGram.")
                        else -> "StreamGram is stopped"
                    }
                }
                val items=state.optJSONArray("accounts")
                val signature=items?.toString().orEmpty()
                if(signature!=accountSignature) {
                    accountSignature=signature;accounts.removeAllViews()
                    if(items!=null) for(i in 0 until items.length()) {
                        val account=items.getJSONObject(i)
                        button(accounts,account.optString("label","Telegram account")) {
                            operation { StreamGramHost.selectAccount(account.getString("id")); status.text="Switching account…" }
                        }
                    }
                }
            }
        }
    }
    override fun onStop() { StreamGramHost.closeSetup(); pairTimer?.cancel(); super.onStop() }
    override fun onDestroy() { authPoll?.cancel(); scope.cancel(); super.onDestroy() }
    private fun dp(value:Int)=(value*resources.displayMetrics.density).toInt()
    private fun label(text:String,size:Int=18)=TextView(this).apply {this.text=text;textSize=size.toFloat();setTextColor(Color.rgb(238,238,238));setPadding(0,dp(8),0,dp(8))}
    private fun button(parent:LinearLayout,text:String,click:()->Unit):Button {
        val dark=GradientDrawable().apply {setColor(Color.rgb(45,45,45));cornerRadius=dp(8).toFloat();setStroke(dp(2),Color.rgb(130,130,130))}
        val focus=GradientDrawable().apply {setColor(Color.rgb(235,235,235));cornerRadius=dp(8).toFloat();setStroke(dp(3),Color.WHITE)}
        return Button(this).apply {
            this.text=text;isAllCaps=false;textSize=18f;isFocusable=true;minimumHeight=dp(52)
            background=StateListDrawable().apply {addState(intArrayOf(android.R.attr.state_focused),focus);addState(intArrayOf(),dark)}
            setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused),intArrayOf()),intArrayOf(Color.rgb(20,20,20),Color.rgb(238,238,238))))
            setOnClickListener {if(!busy) click()}
            parent.addView(this,LinearLayout.LayoutParams(-1,-2).apply {bottomMargin=dp(10)})
        }
    }
    private fun field(title:String,password:Boolean=false,numeric:Boolean=false):EditText {
        detail.addView(label(title))
        return EditText(this).apply {
            textSize=20f;setTextColor(Color.rgb(238,238,238));setHintTextColor(Color.LTGRAY)
            setBackgroundColor(Color.rgb(45,45,45));setPadding(dp(12),dp(8),dp(12),dp(8));minimumHeight=dp(52)
            inputType=if(password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else if(numeric) InputType.TYPE_CLASS_PHONE else InputType.TYPE_CLASS_TEXT
            isSingleLine=true;contentDescription=title;detail.addView(this,LinearLayout.LayoutParams(-1,-2))
        }
    }
    private fun resetDetail() {authPoll?.cancel();pairTimer?.cancel();StreamGramHost.closeSetup();detail.removeAllViews();qrToken=""}
    private fun operation(block:suspend ()->Unit) {
        if(busy)return
        busy=true
        scope.launch {
            try {block()} catch(_:CancellationException) {throw CancellationException()} catch(e:Exception) {
                status.text=if(e is IllegalStateException) e.message else "StreamGram is unavailable. Wait for startup, check your connection, or restart it."
            } finally {busy=false}
        }
    }
    private suspend fun qr(value:String,description:String) {
        val bitmap=withContext(Dispatchers.Default) {
            val matrix=MultiFormatWriter().encode(value,BarcodeFormat.QR_CODE,400,400)
            Bitmap.createBitmap(400,400,Bitmap.Config.ARGB_8888).apply {
                val pixels=IntArray(400*400) {i->if(matrix[i%400,i/400]) Color.BLACK else Color.WHITE}
                setPixels(pixels,0,400,0,0,400,400)
            }
        }
        detail.addView(ImageView(this).apply {setImageBitmap(bitmap);contentDescription=description},LinearLayout.LayoutParams(dp(240),dp(240)))
    }
    private fun openSetup() {
        resetDetail()
        operation {
            val setup=StreamGramHost.rpc(JSONObject().put("action","openSetup"))
            val url=setup.getString("url")
            detail.addView(label("StreamGram setup · same Wi-Fi",22))
            qr(url,"Scan with your phone camera to open StreamGram setup")
            detail.addView(label("Scan with your phone camera. Keep this screen open. Access expires in 10 minutes.",18))
            // The fallback is the complete private pairing URL, intentionally visible only on this screen.
            detail.addView(label(url,14))
            button(detail,"Close phone setup") {resetDetail();status.text="Phone setup closed"}
            pairTimer=scope.launch {delay((setup.getLong("expires")-System.currentTimeMillis()).coerceAtLeast(0));detail.removeAllViews();detail.addView(label("Setup expired. Open a new setup QR."));StreamGramHost.closeSetup()}
        }
    }
    private fun adminLogin() {
        resetDetail();detail.addView(label("Unlock StreamGram",22))
        val password=field("StreamGram admin password",password=true)
        button(detail,"Unlock") {operation {
            StreamGramHost.api("/admin/login",payload=JSONObject().put("password",password.text.toString()))
            password.text.clear();status.text="Unlocked. Connect Telegram using QR or phone/code."
        }}
        detail.addView(label("Use the admin password you chose during phone setup. This is separate from your Telegram two-step password."))
        password.requestFocus()
    }
    private fun telegramQr() {
        resetDetail()
        operation {
            val result=StreamGramHost.api("/auth/qr/generate")
            qrToken=result.getString("qrToken")
            detail.addView(label("Telegram login",22));qr(result.getString("qrCodeData"),"Scan in Telegram Settings, Devices, Link Desktop Device")
            detail.addView(label("On your phone: Telegram → Settings → Devices → Link Desktop Device. This QR signs in on the TV."))
            val password=field("Telegram two-step password (if requested)",password=true)
            button(detail,"Submit two-step password") {operation {checkQr(password.text.toString());password.text.clear()}}
            button(detail,"New Telegram QR") {telegramQr()}
            authPoll=scope.launch {
                val deadline=System.currentTimeMillis()+result.optInt("expiresIn",60)*1000L
                while(isActive && qrToken.isNotEmpty()) {
                    delay(2000)
                    if(System.currentTimeMillis()>deadline) {status.text="Telegram QR expired. Select New Telegram QR.";break}
                    try {if(checkQr(null))break} catch(cancelled:CancellationException) {throw cancelled} catch(_:Exception) {status.text="Telegram QR expired or connection failed. Generate a new QR or use phone/code.";break}
                }
            }
        }
    }
    private suspend fun checkQr(password:String?):Boolean {
        val result=StreamGramHost.api("/auth/qr/status/$qrToken",method=if(password==null) "GET" else "POST",payload=JSONObject().apply {if(password!=null)put("password",password)})
        if(result.optBoolean("passwordRequired")) {authPoll?.cancel();status.text="QR scanned. Enter your Telegram two-step password.";return true}
        if(result.optString("status")=="authorized") {authPoll?.cancel();qrToken="";detail.removeAllViews();detail.addView(label("Telegram connected. Your addon is added automatically.",22));status.text="Telegram connected";return true}
        return false
    }
    private fun phoneLogin() {
        resetDetail();attemptId="";detail.addView(label("Telegram · phone and code",22))
        val phone=field("Phone number, including country code",numeric=true)
        val code=field("Five-digit Telegram verification code",numeric=true)
        val password=field("Telegram two-step password (if required)",password=true)
        button(detail,"Send verification code") {operation {
            val result=StreamGramHost.api("/auth/send-code",payload=JSONObject().put("phone",phone.text.toString()))
            attemptId=result.getString("attemptId");status.text="Code sent. Check Telegram on your phone.";code.requestFocus()
        }}
        button(detail,"Verify and connect") {operation {
            check(attemptId.isNotEmpty()) {"Send a verification code first."}
            val result=StreamGramHost.api("/auth/verify-code",payload=JSONObject().put("phone",phone.text.toString()).put("code",code.text.toString()).put("password",password.text.toString()).put("attemptId",attemptId))
            if(result.optBoolean("passwordRequired")) {status.text="Enter your Telegram two-step password, then verify again.";password.requestFocus()}
            else {code.text.clear();password.text.clear();detail.removeAllViews();detail.addView(label("Telegram connected. Your addon is added automatically.",22));status.text="Telegram connected"}
        }}
        phone.requestFocus()
    }
}
