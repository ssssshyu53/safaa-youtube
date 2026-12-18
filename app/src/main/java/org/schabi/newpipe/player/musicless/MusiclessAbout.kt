package org.schabi.newpipe.player.musicless

import android.content.Context
import android.text.TextUtils
import org.schabi.newpipe.about.License
import org.schabi.newpipe.about.SoftwareComponent
import org.schabi.newpipe.about.getLicenseStylesheet

object MusiclessAbout {
    fun formatLicense(context: Context, text: String): String = "<html><head><meta charset=\"utf-8\"><style>${getLicenseStylesheet(context)}</style>" +
        "</head><body><pre>${TextUtils.htmlEncode(text)}</pre></body></html>"

    val components = arrayOf(
        SoftwareComponent(
            "Musicless",
            "2026",
            "الكتب المُيسّرة",
            "https://github.com/ieasybooks/musicless",
            License("Musicless MIT license", "MIT", "musicless/LICENSE-Musicless")
        ),
        SoftwareComponent(
            "Spleeter",
            "2019-present",
            "Deezer SA",
            "https://github.com/deezer/spleeter",
            License("Spleeter MIT license", "MIT", "musicless/LICENSE-Spleeter")
        ),
        SoftwareComponent(
            "ONNX Runtime",
            "2026",
            "Microsoft",
            "https://onnxruntime.ai/",
            License("ONNX Runtime MIT license", "MIT", "musicless/LICENSE-ONNXRuntime"),
            "1.32.0"
        ),
        SoftwareComponent(
            "ONNX Runtime third-party notices",
            "2026",
            "Microsoft and contributors",
            "https://onnxruntime.ai/",
            License("Third-party notices", "Notices", "musicless/ThirdPartyNotices-ONNXRuntime.txt")
        ),
        SoftwareComponent(
            "Musicless model notices",
            "2026",
            "Musicless contributors",
            "https://github.com/k2-fsa/sherpa-onnx",
            License("Model provenance and hashes", "Notice", "musicless/NOTICE.txt")
        )
    )
}
