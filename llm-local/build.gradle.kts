// Native llama.cpp engine for small on-device language models (GGUF), see src/main/cpp.
// arm64 only, built for ARMv8.2 + dot product + FP16 (same baseline as :whisper-opt): older or
// 32-bit CPUs are far too slow for LLMs anyway. The app checks the CPU before loading it.
plugins {
    id("com.android.library")
}

android {
    namespace = "com.miniichat.llmlocal"
    compileSdk = 34

    defaultConfig {
        minSdk = 26
        ndk { abiFilters += listOf("arm64-v8a") }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DCMAKE_BUILD_TYPE=Release",
                    "-DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16"
                )
                cppFlags += listOf("-O3")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
