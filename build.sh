#!/bin/bash

set -e

source ~/.sdkman/bin/sdkman-init.sh
sdk default java 17.0.13-librca
export ANDROID_HOME=$HOME/Library/Android/sdk
PATH=$PATH:$ANDROID_HOME/emulator
PATH=$PATH:$ANDROID_HOME/tools
PATH=$PATH:$ANDROID_HOME/platform-tools
PATH=$PATH:$ANDROID_HOME/tools/bin
export PATH

# Colors for output
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
BLUE='\033[0;34m'
NC='\033[0m' # No Color

# Script directory
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

echo -e "${BLUE}╔════════════════════════════════════════╗${NC}"
echo -e "${BLUE}║       IR Manager - Build Script         ║${NC}"
echo -e "${BLUE}╚════════════════════════════════════════╝${NC}"
echo

# Check for JDK
if ! command -v java &> /dev/null; then
    echo -e "${RED}❌ Java not found. Please install JDK 17+${NC}"
    exit 1
fi

JAVA_VERSION=$(java -version 2>&1 | grep -oP '(?<=")\d+' | head -1)
echo -e "${GREEN}✓ Java $JAVA_VERSION found${NC}"

if [ "$JAVA_VERSION" -lt 17 ]; then
    echo -e "${YELLOW}⚠ Java $JAVA_VERSION is too old (need 17+)${NC}"
    echo -e "${YELLOW}Use SDKMAN to switch: sdk use java 17.0.13-librca${NC}"
    echo -e "${YELLOW}Or set in gradle.properties: org.gradle.java.home=/path/to/java17${NC}"
    read -p "Continue anyway? (y/n) " -n 1 -r
    echo
    if [[ ! $REPLY =~ ^[Yy]$ ]]; then
        exit 1
    fi
fi

# Check for Android SDK
if [ -z "$ANDROID_HOME" ]; then
    if [ -d "$HOME/Android/sdk" ]; then
        export ANDROID_HOME="$HOME/Android/sdk"
    else
        echo -e "${RED}❌ ANDROID_HOME not set. Please set it or install Android SDK${NC}"
        exit 1
    fi
fi

if [ ! -d "$ANDROID_HOME" ]; then
    echo -e "${RED}❌ Android SDK not found at $ANDROID_HOME${NC}"
    exit 1
fi
echo -e "${GREEN}✓ Android SDK found at: $ANDROID_HOME${NC}"

# Default to debug build
BUILD_TYPE="${1:-debug}"

if [ "$BUILD_TYPE" != "debug" ] && [ "$BUILD_TYPE" != "release" ]; then
    echo -e "${YELLOW}Usage: ./build.sh [debug|release] [--install] [--sign]${NC}"
    echo "  debug   - Build debug APK (default)"
    echo "  release - Build release APK"
    echo "  --install - Install on connected device after build"
    echo "  --sign - Sign release APK (requires keystore)"
    exit 1
fi

INSTALL=false
SIGN=false

for arg in "$@"; do
    [ "$arg" = "--install" ] && INSTALL=true
    [ "$arg" = "--sign" ] && SIGN=true
done

# Check/setup Gradle
echo
echo -e "${BLUE}Checking Gradle version...${NC}"

GRADLE_VERSION=$(gradle --version 2>/dev/null | grep "Gradle" | awk '{print $2}' || echo "0")
REQUIRED_VERSION="8.2"

# Simple version comparison
CURRENT=$(echo $GRADLE_VERSION | cut -d. -f1)
REQUIRED=$(echo $REQUIRED_VERSION | cut -d. -f1)

if [ "$CURRENT" -lt "$REQUIRED" ]; then
    echo -e "${YELLOW}⚠ Gradle $GRADLE_VERSION is too old (need 8.2+)${NC}"
    echo -e "${BLUE}Downloading Gradle 8.4...${NC}"

    # Create gradle home if needed
    mkdir -p "$HOME/.gradle/wrapper/dists"

    # Download and extract gradle 8.4
    GRADLE_ZIP="gradle-8.4-all.zip"
    GRADLE_DIR="$SCRIPT_DIR/.gradle-8.4"

    if [ ! -d "$GRADLE_DIR" ]; then
        cd "$SCRIPT_DIR"
        curl -L -o "$GRADLE_ZIP" "https://services.gradle.org/distributions/gradle-8.4-all.zip" 2>/dev/null || {
            echo -e "${RED}❌ Could not download Gradle. Please install Gradle 8.4 manually.${NC}"
            echo "   brew install gradle@8 (macOS)"
            exit 1
        }
        unzip -q "$GRADLE_ZIP"
        mv gradle-8.4 "$GRADLE_DIR"
        rm "$GRADLE_ZIP"
    fi

    GRADLE_CMD="$GRADLE_DIR/bin/gradle"
else
    echo -e "${GREEN}✓ Gradle $GRADLE_VERSION${NC}"
    GRADLE_CMD="gradle"
fi

# Set signing credentials for release builds from keystore-secrets.json
if [ "$BUILD_TYPE" = "release" ] && [ -f "$SCRIPT_DIR/keystore-secrets.json" ]; then
    echo -e "${BLUE}Loading signing credentials...${NC}"
    export KEYSTORE_PATH="$SCRIPT_DIR/keystore.jks"
    export KEYSTORE_PASSWORD=$(jq -r '.KEYSTORE_PASSWORD' "$SCRIPT_DIR/keystore-secrets.json")
    export KEY_ALIAS=$(jq -r '.KEY_ALIAS' "$SCRIPT_DIR/keystore-secrets.json")
    export KEY_PASSWORD=$(jq -r '.KEY_PASSWORD' "$SCRIPT_DIR/keystore-secrets.json")
fi

# Build
echo
echo -e "${BLUE}Building $BUILD_TYPE APK...${NC}"
# Capitalize first letter (macOS/Linux compatible)
BUILD_TASK="assemble$(echo "$BUILD_TYPE" | awk '{print toupper(substr($0,1,1)) substr($0,2)}')"
$GRADLE_CMD $BUILD_TASK

# Get output path
APK_PATH="app/build/outputs/apk/$BUILD_TYPE/app-$BUILD_TYPE*.apk"
APK_FILE=$(ls $APK_PATH 2>/dev/null | head -1)

if [ -z "$APK_FILE" ]; then
    echo -e "${RED}❌ APK file not found${NC}"
    exit 1
fi

echo -e "${GREEN}✓ Build successful!${NC}"
echo -e "${YELLOW}APK: $APK_FILE${NC}"
echo -e "${YELLOW}Size: $(du -h "$APK_FILE" | cut -f1)${NC}"

# Sign release APK if requested
if [ "$BUILD_TYPE" = "release" ] && [ "$SIGN" = true ]; then
    echo
    echo -e "${BLUE}Signing APK...${NC}"

    if [ ! -f "$SCRIPT_DIR/keystore-secrets.json" ]; then
        echo -e "${RED}❌ Keystore secrets file not found${NC}"
        exit 1
    fi

    KEYSTORE_B64=$(jq -r '.KEYSTORE_BASE64' "$SCRIPT_DIR/keystore-secrets.json")
    KEYSTORE_PASS=$(jq -r '.KEYSTORE_PASSWORD' "$SCRIPT_DIR/keystore-secrets.json")
    KEY_ALIAS=$(jq -r '.KEY_ALIAS' "$SCRIPT_DIR/keystore-secrets.json")
    KEY_PASS=$(jq -r '.KEY_PASSWORD' "$SCRIPT_DIR/keystore-secrets.json")

    # Create temporary keystore
    TEMP_KEYSTORE=$(mktemp)
    echo "$KEYSTORE_B64" | base64 -d > "$TEMP_KEYSTORE"

    # Sign
    jarsigner -verbose -sigalg SHA256withRSA -digestalg SHA-256 \
        -keystore "$TEMP_KEYSTORE" \
        -storepass "$KEYSTORE_PASS" \
        -keypass "$KEY_PASS" \
        "$APK_FILE" "$KEY_ALIAS" > /dev/null 2>&1

    rm "$TEMP_KEYSTORE"
    echo -e "${GREEN}✓ APK signed${NC}"
fi

# Install on device if requested
if [ "$INSTALL" = true ]; then
    echo
    echo -e "${BLUE}Installing on device...${NC}"

    if ! command -v adb &> /dev/null; then
        echo -e "${YELLOW}⚠ adb not found. Skipping install.${NC}"
        echo "  Add Android SDK platform-tools to PATH or run:"
        echo "  adb install \"$APK_FILE\""
    else
        adb install -r "$APK_FILE"
        echo -e "${GREEN}✓ Installed successfully${NC}"
    fi
fi

echo
echo -e "${GREEN}✓ Done!${NC}"
echo -e "${YELLOW}Quick commands:${NC}"
echo "  ./build.sh debug --install      (build debug + install)"
echo "  ./build.sh release --sign       (build + sign release)"
echo "  ./build.sh release --sign --install  (build + sign + install)"
