# T114 Alerta (Android)

App de Android que hace de T114 simulada: se conecta al `cerebro.py` del PC por
Bluetooth (o por Wi-Fi de respaldo), sigue escuchando con la pantalla apagada y,
cuando llega una alerta, hace sonar una sirena por el canal de alarmas, vibra y
muestra la alerta encima de la pantalla de bloqueo. Desde la notificación puedes
responder "Estoy bien" o "Necesito ayuda" sin desbloquear el celular.

## Cómo se compila

GitHub la compila sola. Cada vez que se sube un cambio, GitHub Actions genera el
APK y lo publica en **Releases** con el nombre `T114-Alerta.apk`.

1. Crea un repositorio en GitHub (puede ser privado).
2. Sube todo el contenido de esta carpeta, incluida la carpeta `.github`.
3. Entra a la pestaña **Actions** del repositorio y espera a que termine
   "Compilar APK" (unos 5 minutos la primera vez).
4. Entra a **Releases**, abre "T114 Alerta - versión más reciente" y descarga
   `T114-Alerta.apk`.

Si la compilación falla, abre la ejecución en Actions, copia el error del paso
rojo y compártelo para corregirlo.

## Cómo se instala en el Android

1. Descarga `T114-Alerta.apk` en el celular (desde Releases, o pásalo por cable,
   Drive o WhatsApp).
2. Ábrelo. Android pedirá permiso para "instalar apps desconocidas" desde ese
   navegador o app: actívalo.
3. Abre **T114 Alerta** y acepta los permisos de Bluetooth y notificaciones.

Cada compilación nueva se firma con una llave distinta, así que para actualizar
puede que tengas que desinstalar la versión anterior primero.

## Cómo se usa

- **Bluetooth:** con `cerebro.py` corriendo en el PC, pulsa **Conectar por
  Bluetooth**. Busca el aparato `T114-SIM` y se conecta solo.
- **Wi-Fi:** escribe la IP del PC (por ejemplo `192.168.1.50`) y pulsa
  **Conectar por Wi-Fi**. El celular y el PC deben estar en la misma red.
- **Probar alarma aquí:** hace sonar la alarma sin necesitar el PC.
- **Permitir funcionar en segundo plano:** abre los ajustes de batería. Busca
  T114 Alerta y elige "No optimizar" o "Sin restricciones", para que Android no
  la cierre con la pantalla apagada.

## Límites conocidos

- La alarma suena aunque el celular esté en silencio, pero el modo "No molestar"
  puede bloquearla si no permite alarmas.
- Algunos fabricantes (Xiaomi, Huawei, Samsung con ahorro extremo) cierran apps
  en segundo plano de forma agresiva. El ajuste de batería ayuda.
- En Android 14, mostrar la alerta a pantalla completa puede requerir activar
  "Notificaciones de pantalla completa" en los ajustes de la app. Sin eso, la
  alerta llega como notificación grande con sonido.
