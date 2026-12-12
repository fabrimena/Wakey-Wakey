# Reglas de R8 propias del relay.
#
# gomobile (tailnet.aar) y Conscrypt traen sus propias reglas. De BouncyCastle solo se usan SRP-6a,
# SHA-256 y el armado del certificado autofirmado, sin el proveedor JCA ni reflexión.
-dontwarn javax.naming.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn org.conscrypt.**
