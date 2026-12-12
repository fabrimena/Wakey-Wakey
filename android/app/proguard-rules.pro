# Reglas de R8 propias de la app.
#
# Room, Compose y Navigation traen sus propias reglas. De BouncyCastle solo se usan las clases de
# SRP-6a y SHA-256 directamente (sin el proveedor JCA ni reflexión), así que R8 puede quitar el resto.
-dontwarn javax.naming.**
