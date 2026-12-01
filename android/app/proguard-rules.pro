# SMS Tend's keep rules for R8 (release builds). Activities, services and receivers named in the manifest are kept
# automatically, and Google Play Billing and Play services ship their own rules.

# Readable crash reports in Play Console: keep file names and line numbers (Play de-obfuscates with the mapping file).
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
