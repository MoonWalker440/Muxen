# SPDX-License-Identifier: GPL-2.0-or-later
# Copyright (C) 2026 AnantoArafin

# The app uses no reflection-based serialization. Keep org.json, which is part of the platform.
-keep class org.json.** { *; }

# Readable crash logs.
-dontobfuscate
# Native code looks these classes up by name.
-keep class ai.onnxruntime.** { *; }
-keep class net.mediaarea.** { *; }
-dontwarn ai.onnxruntime.**
-dontwarn net.mediaarea.**
