# LuzAlarma

Despertador que suena con la luz del sol. Un **Arduino UNO R4 WiFi** en la ventana mide la luz y la envía por **Bluetooth (BLE)** a la app Android. Cuando la luz pasa tu umbral, suenan el celular y el buzzer del Arduino.

Proyecto de TI3042 Aplicaciones Móviles para IoT, INACAP Copiapó.

## Cómo funciona

- **Arduino** (`arduino/LuzAlarmaBLE`): módulo LDR en A0, módulo buzzer en el pin 8 y LED de aviso en el pin 13.
- **App** (Kotlin + Jetpack Compose + Firebase):
  - **Dueño:** el celular que se conecta al Arduino. Ve la luz, arma o desarma la alarma, cambia su umbral y aquí suena la alarma.
  - **Invitado (opcional):** otro celular que entra con el código de 6 letras del dueño. Ve la luz por internet y también le suena con su propio umbral.

## Seguridad (ISO/IEC 27001 – 27002)

| Control | Cómo se cumple |
|---|---|
| Control de acceso | Login con Firebase Authentication. Reglas de Firebase: cada usuario solo lee y escribe lo suyo, y solo el dueño escribe el estado y las lecturas (`database.rules.json`). |
| Autenticación del dispositivo | Al conectarse, el Arduino envía un número al azar (reto). La app debe responder `HOLA:reto` cifrado con la clave compartida. Si no lo hace en 5 segundos, el Arduino corta la conexión e ignora los comandos. |
| Cifrado Bluetooth | Todos los mensajes entre la app y el Arduino viajan cifrados con una clave compartida (cifrado tipo Vigenère sobre texto). En cada conexión la clave empieza en otra posición, así el mismo comando se ve distinto cada vez. |
| Cifrado en internet | Firebase y la API de Open-Meteo usan HTTPS/TLS. |
| Solo dispositivos autorizados | La app guarda la dirección del primer Arduino verificado y después solo se conecta a ese. Se puede olvidar desde Ajustes. |
| Validación de datos | El Arduino ignora comandos desconocidos y rechaza umbrales fuera de 10–500 lux. Las reglas de Firebase validan el mismo rango. |
| Mínimo privilegio | Solo los permisos necesarios: Bluetooth ("Dispositivos cercanos"), internet y vibración. La ubicación se elige de una lista, sin GPS. |
| Disponibilidad y contingencia | Reconexión automática, aviso cuando se pierde el Bluetooth, el Arduino suena solo si no hay app y guarda una lectura por minuto (hasta 60), que se envían al reconectar. |

## Comandos del Arduino

Por Bluetooth (cifrados) o por el Monitor Serie a 9600 (cable USB): `ARMAR`, `DESARMAR`, `SONAR`, `PARAR`, `UMBRAL:150`, `ESTADO`.
