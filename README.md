# LEGGA – Function App F-12: Notificaciones Automáticas

## 1. Descripción general

`func-legga-notifica` es una Azure Function desarrollada en Java 17 que implementa el proceso automático de detección y publicación de notificaciones de la plataforma LEGGA.

Su objetivo es identificar situaciones que requieren atención por parte de los usuarios, principalmente:

- Documentos próximos a vencer.
- Documentos vencidos.

La Function forma parte del módulo **F-12 – Notificaciones Automáticas** de LEGGA.

El proceso se ejecuta automáticamente mediante un **Timer Trigger**, consulta directamente la información de los documentos en PostgreSQL y publica las notificaciones en la base de datos de MS-Legajos.

La implementación utiliza conexiones JDBC a PostgreSQL, evitando llamadas HTTP entre microservicios durante la ejecución automática del proceso.

## 2. Tecnologías utilizadas

- Java 17.
- Azure Functions Core Tools 4.
- Azure Functions Java Library.
- Azure Functions – Timer Trigger.
- Maven.
- JDBC.
- PostgreSQL JDBC Driver 42.7.4.
- PostgreSQL.
- Jackson Databind 2.18.2.
- Azure Functions Flex Consumption.
- Azure Application Insights.

## 3. Arquitectura y flujo de ejecución

La Function utiliza un modelo de publicación compartida de notificaciones, basado en el patrón **Broadcast/Pull**.

Para la ejecución automática, la Function establece conexiones JDBC independientes con las bases de datos correspondientes.

### Flujo general

```text
                 AZURE FUNCTIONS
                        |
                        v
                  TIMER TRIGGER
                        |
                        v
                NOTIFICACION TIMER
                        |
                        v
          NOTIFICACION INTEGRACION SERVICE
                        |
              +---------+---------+
              |                   |
              v                   v
       documentos_db          legajos_db
              |                   ^
              v                   |
       CONSULTA DOCUMENTOS        |
              |                   |
       +------+------+            |
       |             |            |
       v             v            |
   DOCUMENTOS    DOCUMENTOS       |
   POR VENCER      VENCIDOS       |
       |             |            |
       +------+------+            |
              |                   |
              v                   |
       CONSTRUCCIÓN DE            |
       NOTIFICACIONES             |
              |                   |
              +-------------------+
                        |
                        v
              legajos.notificacion
                        |
                        v
                    BFF LEGGA
                        |
             CONSULTA SEGÚN PERMISOS
                        |
                        v
              ANGULAR - NOTIFICACIONES
                        |
                        v
             legajos.notificacion_destinatario
              (lectura individual)
```

### Componentes principales

**NotificacionTimer.java**

Es el punto de entrada de la Azure Function.

Responsabilidades:

- Implementar el Timer Trigger.
- Iniciar automáticamente el proceso de revisión.
- Invocar a `NotificacionIntegracionService`.
- Registrar el resultado de cada ejecución.
- Registrar los errores cuando ocurre una excepción.

**NotificacionIntegracionService.java**

Contiene la lógica de procesamiento e integración con PostgreSQL.

Sus responsabilidades son:

1. Obtener y validar las variables de configuración.
2. Establecer conexión con `documentos_db`.
3. Establecer conexión con `legajos_db`.
4. Consultar documentos próximos a vencer.
5. Consultar documentos vencidos.
6. Construir las notificaciones correspondientes.
7. Generar claves de idempotencia.
8. Publicar las notificaciones directamente en PostgreSQL.
9. Evitar publicaciones duplicadas mediante restricciones de idempotencia.

## 4. Funcionamiento del Timer Trigger

El proceso se ejecuta automáticamente utilizando una expresión CRON configurable mediante la variable:

`NOTIFICACIONES_CRON`

La programación configurada actualmente en Azure es:

```text
0 30 10 * * *
```

Azure Functions interpreta esta expresión en UTC.

Durante el horario de verano de Chile continental (UTC-3), corresponde a una ejecución diaria a las 07:30 horas de Chile.

La periodicidad puede modificarse mediante la configuración de la Function App, sin necesidad de modificar el código Java.

En las pruebas locales se utilizaron ejecuciones de intervalo corto para validar el comportamiento del proceso.

## 5. Reglas de detección de vencimientos

La implementación contempla dos situaciones:

### 5.1 Documentos próximos a vencer

Se consultan documentos cuya fecha de vencimiento se encuentra entre la fecha actual y los próximos dos días.

Tipo de notificación:

`DOCUMENTO_POR_VENCER`

Consulta utilizada:

```sql
SELECT id, legajo_id, nombre_visible, nombre_original, fecha_vencimiento
FROM documentos.documento
WHERE institucion_id = ?
  AND estado = 'ASOCIADO'
  AND fecha_vencimiento BETWEEN ? AND ?
```

### 5.2 Documentos vencidos

Se consultan documentos cuya fecha de vencimiento es anterior a la fecha actual.

Tipo de notificación:

`DOCUMENTO_VENCIDO`

Consulta utilizada:

```sql
SELECT id, legajo_id, nombre_visible, nombre_original, fecha_vencimiento
FROM documentos.documento
WHERE institucion_id = ?
  AND estado = 'ASOCIADO'
  AND fecha_vencimiento < ?
```

### Consideraciones

- Solo se consideran documentos con estado `ASOCIADO`.
- Los documentos sin fecha de vencimiento (`NULL`) no generan alertas.
- Los documentos desvinculados no generan alertas.
- La consulta considera la institución configurada mediante `INSTITUCION_ID`.
- La ventana de dos días es la regla inicial implementada.
- La detección de legajos incompletos queda pendiente de la implementación funcional de F-09.

## 6. Conexión e integración con PostgreSQL

La Function utiliza JDBC para conectarse directamente a las bases de datos de LEGGA.

### 6.1 Base de datos documentos_db

Esta base de datos contiene la información de los documentos administrados por MS-Documentos.

La Function consulta la tabla:

`documentos.documento`

Utiliza los siguientes campos:

- `id`
- `legajo_id`
- `nombre_visible`
- `nombre_original`
- `fecha_vencimiento`
- `estado`
- `institucion_id`

Las consultas consideran únicamente documentos asociados y pertenecientes a la institución configurada.

### 6.2 Base de datos legajos_db

Esta base de datos contiene las notificaciones de LEGGA.

La Function publica directamente en:

`legajos.notificacion`

La tabla almacena:

- `id`
- `institucion_id`
- `tipo`
- `titulo`
- `mensaje`
- `entidad_tipo`
- `entidad_id`
- `creada_en`
- `metadata`
- `idempotency_key`

La inserción utiliza:

```sql
INSERT INTO legajos.notificacion (
    institucion_id,
    tipo,
    titulo,
    mensaje,
    entidad_tipo,
    entidad_id,
    metadata,
    idempotency_key
)
VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?)
ON CONFLICT (idempotency_key) DO NOTHING
RETURNING id;
```

La restricción de unicidad sobre `idempotency_key` permite evitar publicaciones duplicadas.

### 6.3 Manejo de conexiones

Las conexiones se establecen utilizando las variables de entorno de PostgreSQL.

Se utiliza:

- JDBC Driver de PostgreSQL.
- Puerto 5432.
- Conexión SSL mediante `require`.
- Credenciales configuradas en el entorno de ejecución.

Las credenciales no se almacenan directamente en el código fuente.

## 7. Decisiones arquitectónicas

### 7.1 Modelo Broadcast/Pull

Se decidió implementar un modelo de publicación compartida.

La Function no distribuye notificaciones directamente a cada usuario.

En su lugar:

1. Detecta una situación que requiere atención.
2. Publica una notificación compartida en `legajos.notificacion`.
3. El BFF consulta las notificaciones disponibles.
4. El BFF controla la visibilidad según la identidad, institución y permisos correspondientes.
5. Cada usuario puede consultar y marcar sus notificaciones como leídas.

**Principio arquitectónico:**

"Se publican notificaciones compartidas y cada usuario las consulta según sus permisos."

### 7.2 Conexión directa mediante JDBC

Se decidió utilizar conexión JDBC directa a PostgreSQL desde la Azure Function.

Esta decisión permite:

- Evitar llamadas HTTP entre microservicios durante la ejecución del Timer.
- Reducir dependencias de conectividad entre servicios desplegados en distintas regiones.
- Consultar las bases de datos necesarias para el proceso.
- Mantener el proceso automático independiente de la disponibilidad del BFF.

La Function utiliza las bases de datos existentes, sin crear una base adicional.

### 7.3 Separación de responsabilidades

La Function se encarga exclusivamente de la detección automática y publicación de alertas.

PostgreSQL almacena la información de documentos y las publicaciones de notificaciones en sus respectivas bases de datos.

El BFF mantiene la validación de identidad, institución y permisos para las consultas de los usuarios.

Angular se encarga de visualizar las notificaciones y permitir su interacción.

### 7.4 Idempotencia

Se implementó una clave de idempotencia para evitar publicaciones duplicadas durante ejecuciones sucesivas del Timer.

Su estructura es:

```text
institucionId:documentoId:tipoNotificacion
```

Esto permite distinguir entre:

- `DOCUMENTO_POR_VENCER`
- `DOCUMENTO_VENCIDO`

La restricción de unicidad de la base de datos y la cláusula `ON CONFLICT DO NOTHING` impiden insertar nuevamente una notificación con la misma clave.

### 7.5 Lectura individual

La publicación de notificaciones es compartida, pero la lectura es individual por usuario.

El estado individual se almacena en:

`legajos.notificacion_destinatario`

Esta tabla permite registrar:

- Usuario asociado a la lectura.
- Notificación correspondiente.
- Estado de lectura (`NO_LEIDA` o `LEIDA`).
- Fecha de lectura.

La Function no crea destinatarios individuales ni modifica los estados de lectura. Esta responsabilidad corresponde al flujo de consulta e interacción de los usuarios mediante el BFF.

De esta manera, marcar una notificación como leída no modifica el estado de lectura de los demás usuarios.

### 7.6 Alcance de la primera versión

Para esta implementación se decidió:

- No utilizar Event Grid.
- No implementar un Outbox específico para F-12.
- No distribuir notificaciones mediante email, SMS o WhatsApp.
- No generar notificaciones por operaciones ordinarias.
- No duplicar el historial de auditoría de F-08.
- No generar alertas de legajos incompletos hasta contar con la implementación funcional de F-09.
- No crear un microservicio adicional para notificaciones automáticas.

## 8. Configuración y variables de entorno

La Function utiliza variables de entorno para configurar su ejecución y conexión con PostgreSQL.

### 8.1 Variables de configuración

| Variable | Descripción |
|---|---|
| `NOTIFICACIONES_CRON` | Programación del Timer Trigger |
| `INSTITUCION_ID` | Identificador de la institución procesada |
| `PGHOST` | Servidor PostgreSQL |
| `PGPORT` | Puerto de PostgreSQL |
| `PGUSER` | Usuario de conexión |
| `PGPASSWORD` | Contraseña de conexión |
| `PGSSLMODE` | Configuración SSL |
| `PGDATABASE_DOCUMENTOS` | Base de datos de documentos |
| `PGDATABASE_LEGAJOS` | Base de datos de notificaciones |

### 8.2 Configuración local

Para ejecutar las pruebas locales se utilizan variables de entorno configuradas en PowerShell.

Ejemplo:

```powershell
$env:PGHOST="servidor-postgresql"
$env:PGPORT="5432"
$env:PGUSER="usuario"
$env:PGPASSWORD="contraseña"
$env:PGSSLMODE="require"

$env:PGDATABASE_DOCUMENTOS="documentos_db"
$env:PGDATABASE_LEGAJOS="legajos_db"

$env:INSTITUCION_ID="identificador-institucion"
```

Los valores reales de las credenciales no deben publicarse en GitHub.

### 8.3 Configuración en Azure

Las variables de entorno se administran desde la configuración de la Function App:

`func-legga-notifica`

Se utilizan Azure Application Settings para almacenar los parámetros de conexión y ejecución.

## 9. Despliegue en Azure

La Function se encuentra desplegada en Azure.

### Recursos utilizados

| Recurso | Configuración |
|---|---|
| Function App | `func-legga-notifica` |
| Runtime | Java 17 |
| Plan | Flex Consumption |
| Región | Brazil South |
| Storage Account | `stleggaf12notifica` |
| Application Insights | Asociado a la Function App |
| Sistema de base de datos | Azure Database for PostgreSQL |

La ejecución se encuentra programada mediante Timer Trigger y utiliza las variables de entorno configuradas en Azure.

## 10. Pruebas realizadas

Se realizaron pruebas locales y validaciones posteriores al despliegue.

### 10.1 Conexión con PostgreSQL

Se verificó que la Function pudiera establecer conexiones JDBC independientes con:

- `documentos_db`
- `legajos_db`

**Resultado:** conexión exitosa con ambas bases de datos.

### 10.2 Detección de documentos próximos a vencer

Se modificó temporalmente la fecha de vencimiento de un documento de prueba para validar la detección.

Se verificó que:

- La Function detectara el documento.
- Se publicara una notificación `DOCUMENTO_POR_VENCER`.
- Una segunda ejecución no generara una publicación duplicada.

**Resultado:** prueba exitosa e idempotencia confirmada.

### 10.3 Detección de documentos vencidos

Se modificó temporalmente la fecha de vencimiento de otro documento para validar la detección de vencimientos anteriores a la fecha actual.

Se verificó la publicación de:

`DOCUMENTO_VENCIDO`

También se comprobó que la notificación quedara almacenada correctamente en `legajos.notificacion`.

**Resultado:** detección y publicación exitosas.

### 10.4 Restauración de datos de prueba

Finalizadas las pruebas, las fechas de vencimiento modificadas temporalmente fueron restauradas a `NULL`.

### 10.5 Ejecución en Azure

Después del despliegue de la implementación JDBC se verificó una ejecución exitosa del Timer Trigger.

En los registros de ejecución se obtuvo:

```text
F-12: Iniciando revisión de vencimientos.
F-12: Proceso finalizado. Alertas procesadas: 0
Executed 'Functions.NotificacionTimer' (Succeeded)
```

El resultado de cero alertas fue consistente con los datos de prueba restaurados.

**Resultado:** despliegue y ejecución en Azure verificados.

### 10.6 Validación de la interfaz de notificaciones

Se realizaron pruebas desde la interfaz Angular de LEGGA.

Se verificó:

- Visualización de notificaciones.
- Marcado individual como leída.
- Actualización del contador de notificaciones no leídas.
- Filtrado por estado.
- Filtrado por tipo.
- Búsqueda por nombre.
- Respuestas HTTP 200 en consultas.
- Respuesta HTTP 204 en la acción de marcado como leída.

**Resultado:** funcionalidades visuales y operaciones probadas correctamente.

## 11. Consideraciones y funcionalidades pendientes

La implementación actual de F-12 contempla la detección y publicación automática de documentos próximos a vencer y vencidos.

Las siguientes funcionalidades quedan sujetas a validaciones o desarrollos posteriores:

- Integración y validación completa de las reglas de visibilidad individual en el BFF.
- Confirmación de persistencia del estado de lectura después de recargar la interfaz.
- Validación específica de idempotencia para `DOCUMENTO_VENCIDO`.
- Paginación de notificaciones, si corresponde al alcance de la interfaz.
- Alertas de legajos incompletos, sujetas a la implementación funcional de F-09.

Estas consideraciones no modifican el patrón arquitectónico Broadcast/Pull definido para F-12.

## 12. Repositorio

Código fuente de la Azure Function:

[GitHub – Legga-func-legga-notifica](https://github.com/CrisDebug/Legga-func-legga-notifica)

Rama principal:

`master`

El repositorio contiene el código fuente y la configuración de construcción Maven.

Las credenciales y configuraciones locales sensibles deben mantenerse fuera del control de versiones.

---

**LEGGA – F-12: Notificaciones Automáticas**

Azure Function desarrollada en Java 17 para la detección automática de vencimientos y publicación de notificaciones mediante el patrón Broadcast/Pull.