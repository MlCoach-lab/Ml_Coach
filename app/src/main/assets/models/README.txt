ML Coach v1.0 uses a hybrid offline pipeline:
1. Pure-Kotlin minimap color/zone heuristic detector (built in).
2. On-device ML Kit Text Recognition (bundled Latin model) for clock/score/respawn OCR.

Optional future model slot:
Place a quantized TFLite detector here (e.g., minimap_hero_detector.tflite)
and wire it in VisionAnalyzer if you later train a custom hero-marker model.
