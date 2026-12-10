pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "SimpleTunnelSSHForAndroid"

include(":src:SimpleTunnelSSH.App")
include(":src:SimpleTunnelSSH.Core")
include(":tests:SimpleTunnelSSH.Core.Tests")

project(":src:SimpleTunnelSSH.App").projectDir = file("src/SimpleTunnelSSH.App")
project(":src:SimpleTunnelSSH.Core").projectDir = file("src/SimpleTunnelSSH.Core")
project(":tests:SimpleTunnelSSH.Core.Tests").projectDir = file("tests/SimpleTunnelSSH.Core.Tests")
