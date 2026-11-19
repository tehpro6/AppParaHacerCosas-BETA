# Configurar la firma de actualizaciones (una sola vez)

La app solo aplica actualizaciones de interfaz si el paquete viene firmado con TU clave.
Hasta que hagas esto, las actualizaciones "por dentro" se rechazan (a propósito).

## 1. Generar la clave (en tu PC, nunca la subas al repo)

    openssl ecparam -name prime256v1 -genkey -noout -out ota_private.pem
    openssl ec -in ota_private.pem -pubout -outform DER | base64 -w0 > ota_public.b64
    base64 -w0 ota_private.pem > ota_private.b64

## 2. Poner la clave pública en la app
Copia el contenido de `ota_public.b64` en `OTA_PUBLIC_KEY` dentro de
`app/src/main/java/com/botcosas/embeds/OtaUpdater.java`.

## 3. Poner la clave privada en GitHub
Repo que compila -> Settings -> Secrets and variables -> Actions -> New secret:
  nombre: OTA_SIGNING_KEY
  valor : contenido de `ota_private.b64`
Después guarda `ota_private.pem` en un lugar seguro (gestor de contraseñas) y bórrala del PC.

## 4. Compilar e instalar
Compila una versión nueva e instálala (el APK, esta vez a mano). Desde ahí las
actualizaciones por dentro solo se aplican si el workflow las firmó.
