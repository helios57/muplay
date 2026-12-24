plugins {
  id("nitrosonic.android.library")
  id("nitrosonic.android.compose")
}

android {
  namespace = "io.github.helios57.nitrosonic.designsystem"
}

dependencies {
  implementation(libs.compose.ui)
  implementation(libs.compose.material3)
}
