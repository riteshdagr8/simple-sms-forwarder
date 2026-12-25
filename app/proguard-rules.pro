# Keep JavaMail provider registrations (loaded via ServiceLoader / META-INF)
-keep class javax.mail.** { *; }
-keep class com.sun.mail.** { *; }
-keep class myjava.awt.datatransfer.** { *; }
-keep class com.sun.activation.registries.** { *; }
-dontwarn java.awt.**
-dontwarn javax.activation.**
