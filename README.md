# PageOne DocTools for Android

Open-source, 100% offline Android/Kotlin toolkit powering core document engines inside **[PageOne: PDF Scanner & Editor](https://play.google.com/store/apps/details?id=com.srapps.PageOne)** by **SRApps Studio**.

> Looking for the full consumer app with CameraX Live Scanner, PDF Reader/Editor, 11-Language Offline OCR UI, and Hardware Keystore AES-256 Vault?
> **[Download PageOne on Google Play Store](https://play.google.com/store/apps/details?id=com.srapps.PageOne)**

---

## Included Open-Source Engines (`:pageone-tools`)

1. **`TargetKbPdfCompressor`** (`com.srapps.pageone.tools.pdf`)
   - Binary-search DPI/JPEG ladder (`220 DPI` -> `90 DPI` legibility floor) to hit exact upload limits (`100 KB`, `200 KB`, `500 KB`, `1 MB`, or custom KB) for UPSC, SSC, IBPS, PAN, and Passport portals.
2. **`ExamImageCompressorEngine` & Presets** (`com.srapps.pageone.tools.portal`)
   - Exact pixel dimension center-cropping + binary-search KB compression + clean white-paper & dark-ink signature booster + parallel batch export (`JPG` / `PNG` / merged `PDF`).
3. **`AadhaarMaskingEngine`** (`com.srapps.pageone.tools.privacy`)
   - 100% offline ML Kit regex + bounding-box pipeline that masks strictly the **first 8 digits** of 12-digit `4-4-4` Aadhaar numbers (ignoring 16-digit VID), renders password-protected e-Aadhaar PDFs, burns opaque boxes, and verifies zero recoverable text via PDFBox.
4. **Pure-Kotlin OOXML Writers & Parser** (`com.srapps.pageone.tools.ooxml`)
   - Lightweight zero-Apache-POI Android writers/parsers for Word (`.docx` with Unicode/Indic/RTL support) and Excel (`.xlsx` + UTF-8 BOM `.csv`).
5. **`DocumentEdgeDetector`** (`com.srapps.pageone.tools.scanner`)
   - OpenCV multi-pass quadrilateral detector (morphological close + Otsu + adaptive Canny) for document corner detection.

---

## Installation (JitPack)

Add JitPack to `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        maven { url = uri("https://jitpack.io") }
    }
}
```

Add the dependency:

```kotlin
dependencies {
    implementation("com.github.srappsdevs-bit:pageone-doc-tools:1.0.0")
}
```

---

## Support & Sponsorship

If these engines save weeks of Android development time for you or your company:

- **Sponsor on GitHub:** Click the **Sponsor** button above (`.github/FUNDING.yml`)
- **Enterprise / B2B Support & Custom Integrations:** `srappsdevs@gmail.com`

---

## License

Licensed under the **Apache License 2.0** — see [LICENSE](LICENSE).
