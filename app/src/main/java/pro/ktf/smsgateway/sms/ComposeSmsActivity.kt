package pro.ktf.smsgateway.sms

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import pro.ktf.smsgateway.R

/** Required for the default SMS app role. The gateway has no compose UI. */
class ComposeSmsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Toast.makeText(this, R.string.compose_not_supported, Toast.LENGTH_LONG).show()
        finish()
    }
}
