package com.kurd.vpn

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kurd.vpn.core.TunnelState
import com.kurd.vpn.vpn.KurdVpnService

class MainActivity : ComponentActivity() {
    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) startVpnService()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                val state by KurdVpnService.state.collectAsState()
                val error by KurdVpnService.lastError.collectAsState()
                Surface(Modifier.fillMaxSize(), color = Color(0xFF0B0B10)) {
                    Column(
                        Modifier.fillMaxSize().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(
                            Modifier.size(180.dp).clip(CircleShape).background(
                                Brush.radialGradient(listOf(Color(0xFFE53935), Color(0xFF1A0505)))
                            ),
                            contentAlignment = Alignment.Center
                        ) { Text("KURD\nVPN", color = Color.White, fontSize = 28.sp) }
                        Spacer(Modifier.height(24.dp))
                        Text("وضعیت: $state", color = Color.White)
                        error?.let { Spacer(Modifier.height(8.dp)); Text(it, color = Color(0xFFFF8A80)) }
                        Spacer(Modifier.height(24.dp))
                        Button(
                            onClick = {
                                if (state == TunnelState.CONNECTED || state == TunnelState.CONNECTING) {
                                    startService(Intent(this@MainActivity, KurdVpnService::class.java).setAction(KurdVpnService.ACTION_STOP))
                                } else {
                                    val prepare = VpnService.prepare(this@MainActivity)
                                    if (prepare != null) vpnPermission.launch(prepare) else startVpnService()
                                }
                            },
                            shape = RoundedCornerShape(16.dp)
                        ) { Text(if (state == TunnelState.CONNECTED) "قطع اتصال" else "اتصال") }
                        Spacer(Modifier.height(12.dp))
                        Text("فاز ۱ — اسکلت پروژه. هستهٔ اتصال در فاز ۳ اضافه می‌شود.", color = Color(0xFF9E9E9E), fontSize = 13.sp)
                    }
                }
            }
        }
    }

    private fun startVpnService() {
        val intent = Intent(this, KurdVpnService::class.java)
            .setAction(KurdVpnService.ACTION_START)
            .putExtra(KurdVpnService.EXTRA_METHOD, "singbox")
        startForegroundService(intent)
    }
}
