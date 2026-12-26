package com.shbridge.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Displayed when the user opens the Privacy Policy / Permission Rationale link
 * from inside Android Health Connect settings.
 */
class PermissionsRationaleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "SH → Health Connect 개인정보 및 권한 안내",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "이 앱은 기기 안에서만 동작하는 개인용 건강 데이터 연결 도구입니다.\n\n" +
                                "1. 약 30분마다 자동으로, 또는 '지금 동기화'를 누를 때 삼성 헬스에서 걸음과 운동을 읽습니다.\n" +
                                "2. 읽은 데이터를 이 휴대폰의 Health Connect에 써서 Muse 등 다른 건강 앱이 읽을 수 있게 합니다.\n" +
                                "3. 인터넷에 연결하지 않고, 외부 서버로 데이터를 보내지 않으며, 분석 로그를 수집하지 않습니다.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = { finish() }) {
                            Text("확인")
                        }
                    }
                }
            }
        }
    }
}
