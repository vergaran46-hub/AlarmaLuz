#include <ArduinoBLE.h>

// ---------- Pines ----------
const int PIN_LDR = A0;
const int PIN_BUZZER = 8;
const int PIN_AVISO = 13;

// ---------- Ajustes ----------
const unsigned long CADA_LECTURA = 1000;
const unsigned long CADA_GUARDADO = 60000;
const unsigned long MAX_SONANDO = 300000;
const int MAX_GUARDADAS = 60;

// ---------- BLE ----------
BLEService servicio("19B10000-E8F2-537E-4F6C-D104768A1214");
BLEIntCharacteristic luzChar("19B10001-E8F2-537E-4F6C-D104768A1214", BLERead | BLENotify);
BLEStringCharacteristic comandoChar("19B10002-E8F2-537E-4F6C-D104768A1214", BLEWrite, 20);
BLEStringCharacteristic estadoChar("19B10003-E8F2-537E-4F6C-D104768A1214", BLERead | BLENotify, 40);
BLEStringCharacteristic historialChar("19B10004-E8F2-537E-4F6C-D104768A1214", BLERead | BLENotify, 20);

// ---------- Estado ----------
bool conectado = false;
bool armada = true;
bool sonando = false;
bool estabaOscuro = true;
int umbral = 100;
int luz = 0;
int ultimaEnviada = -100;

unsigned long ultimaLectura = 0;
unsigned long inicioSonido = 0;
unsigned long ultimoPitido = 0;
bool pitidoOn = false;
unsigned long momentoConexion = 0;

// ---------- Almacenamiento temporal ----------
int guardadasLux[MAX_GUARDADAS];
unsigned long guardadasMs[MAX_GUARDADAS];
int cantidadGuardadas = 0;
int siguienteEnviar = 0;
unsigned long ultimoGuardado = 0;
unsigned long ultimoEnvioHistorial = 0;

// ---------- Inicio ----------
void setup() {
  Serial.begin(9600);
  pinMode(PIN_BUZZER, OUTPUT);
  digitalWrite(PIN_BUZZER, HIGH);
  pinMode(PIN_AVISO, OUTPUT);

  if (!BLE.begin()) {
    Serial.println("Error: no se pudo iniciar el Bluetooth");
    while (true) {
      digitalWrite(PIN_AVISO, HIGH);
      delay(100);
      digitalWrite(PIN_AVISO, LOW);
      delay(100);
    }
  }

  BLE.setLocalName("LuzAlarma");
  BLE.setAdvertisedService(servicio);
  servicio.addCharacteristic(luzChar);
  servicio.addCharacteristic(comandoChar);
  servicio.addCharacteristic(estadoChar);
  servicio.addCharacteristic(historialChar);
  BLE.addService(servicio);

  BLE.setEventHandler(BLEConnected, alConectar);
  BLE.setEventHandler(BLEDisconnected, alDesconectar);
  comandoChar.setEventHandler(BLEWritten, alRecibirComando);

  luzChar.writeValue(0);
  enviarEstado();
  BLE.advertise();

  Serial.println("LuzAlarma lista. Esperando conexion Bluetooth...");
  Serial.println("Comandos: ARMAR, DESARMAR, SONAR, PARAR, UMBRAL:150, ESTADO");
}

void loop() {
  BLE.poll();
  unsigned long ahora = millis();

  if (ahora - ultimaLectura >= CADA_LECTURA) {
    ultimaLectura = ahora;
    luz = leerLux();

    if (abs(luz - ultimaEnviada) >= 3) {
      luzChar.writeValue(luz);
      ultimaEnviada = luz;
      Serial.print("Luz: ");
      Serial.print(luz);
      Serial.println(" lux");
    }

    revisarUmbral();
    if (!conectado) guardarSinConexion(ahora);
  }

  leerSerial();
  manejarSonido(millis());
  if (conectado) enviarHistorial(ahora);
}

// ---------- Sensor ----------
int leerLux() {
  int adc = analogRead(PIN_LDR);
  if (adc <= 0) adc = 1;
  if (adc >= 1023) adc = 1022;
  float resistencia = 10000.0 * adc / (1023 - adc);
  float lux = 500.0 / (resistencia / 1000.0);
  return (int) lux;
}

// ---------- Comandos ----------
void alRecibirComando(BLEDevice central, BLECharacteristic caracteristica) {
  procesarComando(comandoChar.value(), "Bluetooth");
}

void leerSerial() {
  if (Serial.available() > 0) {
    String texto = Serial.readStringUntil('\n');
    procesarComando(texto, "Serial");
  }
}

void procesarComando(String comando, String origen) {
  comando.trim();
  comando.toUpperCase();
  Serial.print("Comando por ");
  Serial.print(origen);
  Serial.print(": ");
  Serial.println(comando);

  if (comando == "ARMAR") {
    armada = true;
  } else if (comando == "DESARMAR") {
    armada = false;
    sonando = false;
  } else if (comando == "SONAR") {
    empezarSonar();
  } else if (comando == "PARAR") {
    sonando = false;
  } else if (comando.startsWith("UMBRAL:")) {
    int valor = comando.substring(7).toInt();
    if (valor >= 10 && valor <= 500) {
      umbral = valor;
    } else {
      Serial.println("Umbral rechazado: debe estar entre 10 y 500");
    }
  } else if (comando == "ESTADO") {
  } else {
    Serial.println("Comando desconocido: se ignora");
    return;
  }
  enviarEstado();
}

void enviarEstado() {
  String estado = "armada=" + String(armada ? 1 : 0) +
                  ";sonando=" + String(sonando ? 1 : 0) +
                  ";umbral=" + String(umbral);
  estadoChar.writeValue(estado);
  Serial.print("Estado: ");
  Serial.println(estado);
}

// ---------- Conexion ----------
void alConectar(BLEDevice central) {
  conectado = true;
  momentoConexion = millis();
  siguienteEnviar = 0;
  Serial.print("Conectado a: ");
  Serial.println(central.address());
  enviarEstado();
}

void alDesconectar(BLEDevice central) {
  conectado = false;
  Serial.println("Conexion perdida. Modo autonomo activado.");
  BLE.advertise();
}

// ---------- Alarma ----------
void revisarUmbral() {
  int margen = max(10, umbral / 5);
  if (luz < umbral - margen) {
    estabaOscuro = true;
  } else if (luz >= umbral) {
    if (!conectado && estabaOscuro && armada && !sonando) {
      Serial.println("Sin app conectada: la alarma suena por si sola");
      empezarSonar();
    }
    estabaOscuro = false;
  }
}

void empezarSonar() {
  sonando = true;
  inicioSonido = millis();
}

void manejarSonido(unsigned long ahora) {
  if (sonando) {
    if (ahora - inicioSonido >= MAX_SONANDO) {
      sonando = false;
      enviarEstado();
      return;
    }
    if (ahora - ultimoPitido >= 300) {
      ultimoPitido = ahora;
      pitidoOn = !pitidoOn;
      if (pitidoOn) {
        tone(PIN_BUZZER, 2000);
        digitalWrite(PIN_AVISO, HIGH);
      } else {
        noTone(PIN_BUZZER);
        digitalWrite(PIN_BUZZER, HIGH);
        digitalWrite(PIN_AVISO, LOW);
      }
    }
  } else {
    noTone(PIN_BUZZER);
    digitalWrite(PIN_BUZZER, HIGH);
    pitidoOn = false;
    if (conectado) {
      digitalWrite(PIN_AVISO, LOW);
    } else {
      digitalWrite(PIN_AVISO, ((ahora / 1000) % 2 == 0) ? HIGH : LOW);
    }
  }
}

// ---------- Almacenamiento temporal ----------
void guardarSinConexion(unsigned long ahora) {
  if (ahora - ultimoGuardado < CADA_GUARDADO) return;
  ultimoGuardado = ahora;

  if (cantidadGuardadas == MAX_GUARDADAS) {
    for (int i = 1; i < MAX_GUARDADAS; i++) {
      guardadasLux[i - 1] = guardadasLux[i];
      guardadasMs[i - 1] = guardadasMs[i];
    }
    cantidadGuardadas--;
  }
  guardadasLux[cantidadGuardadas] = luz;
  guardadasMs[cantidadGuardadas] = ahora;
  cantidadGuardadas++;
}

void enviarHistorial(unsigned long ahora) {
  if (cantidadGuardadas == 0) return;
  if (ahora - momentoConexion < 3000) return;
  if (ahora - ultimoEnvioHistorial < 200) return;
  ultimoEnvioHistorial = ahora;

  unsigned long segundosAtras = (ahora - guardadasMs[siguienteEnviar]) / 1000;
  historialChar.writeValue(String(segundosAtras) + "," + String(guardadasLux[siguienteEnviar]));
  siguienteEnviar++;

  if (siguienteEnviar >= cantidadGuardadas) {
    Serial.print("Historial enviado: ");
    Serial.print(cantidadGuardadas);
    Serial.println(" lecturas");
    cantidadGuardadas = 0;
    siguienteEnviar = 0;
  }
}
