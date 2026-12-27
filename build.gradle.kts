val releaseVersion = providers.gradleProperty("versionName").get()

allprojects {
    group = "np.com.manjultamrakar.relay"
    version = releaseVersion
}
