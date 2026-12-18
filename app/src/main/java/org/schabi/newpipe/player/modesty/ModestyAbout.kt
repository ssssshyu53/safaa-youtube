package org.schabi.newpipe.player.modesty

import org.schabi.newpipe.about.License
import org.schabi.newpipe.about.SoftwareComponent

object ModestyAbout {
    val components = arrayOf(
        SoftwareComponent(
            "Cover people · YuNet",
            "2023",
            "OpenCV Zoo contributors",
            "https://github.com/opencv/opencv_zoo",
            License("YuNet MIT license", "MIT", "modesty/LICENSE-YuNet")
        ),
        SoftwareComponent(
            "Cover people · genderage (Women/Men)",
            "2021",
            "InsightFace contributors",
            "https://github.com/deepinsight/insightface",
            License("InsightFace model license", "Non-commercial research", "modesty/LICENSE-genderage")
        ),
        SoftwareComponent(
            "Cover people · YOLO11n-seg",
            "2024",
            "Ultralytics",
            "https://github.com/ultralytics/ultralytics",
            License("Ultralytics AGPL-3.0 license", "AGPL-3.0", "modesty/LICENSE-yolo11n-seg")
        ),
        SoftwareComponent(
            "Cover people · nsfw_model",
            "2018",
            "Gant Laborde",
            "https://github.com/GantMan/nsfw_model",
            License("nsfw_model MIT license", "MIT", "modesty/LICENSE-nsfw")
        ),
        SoftwareComponent(
            "Cover people · Naqi (idea and model choices)",
            "2026",
            "Haitham Assoli",
            "https://github.com/haithamassoli/NaqiHalalVideoFilter",
            License("Model credits", "Notice", "modesty/NOTICE.txt")
        )
    )
}
