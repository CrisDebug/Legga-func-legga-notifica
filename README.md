# LEGGA – Function App F-12: Notificaciones Automáticas

## 1. Descripción general

`func-legga-notifica` es una Azure Function desarrollada en Java 17 que implementa el proceso automático de detección y publicación de notificaciones de la plataforma LEGGA.

Su objetivo es identificar situaciones que requieren atención por parte de los usuarios, principalmente documentos próximos a vencer y documentos vencidos.

La Function forma parte del módulo **F-12 – Notificaciones Automáticas** de LEGGA.

El proceso se ejecuta automáticamente mediante un **Timer Trigger**, consulta la información de los documentos en MS-Documentos y publica las notificaciones en MS-Legajos.

## 2. Tecnologías utilizadas

- Java 17.
- Azure Functions Core Tools 4.
- Azure Functions Java Library.
- Maven.
- Jackson Databind.
- HTTP Client de Java.
- Azure Functions – Timer Trigger.

## 3. Arquitectura y flujo de ejecución

La Function utiliza un modelo de publicación compartida de notificaciones, basado en el patrón Broadcast/Pull.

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
                    v
             MS-DOCUMENTOS
                    |
          +---------+---------+
          |                   |
          v                   v
    DOCUMENTOS           DOCUMENTOS
    POR VENCER             VENCIDOS
          |                   |
          +---------+---------+
                    |
                    v
             MS-LEGAJOS
                    |
                    v
          POST /api/notificaciones/publicar
                    |
                    v
             POSTGRESQL
                    |
                    v
             BFF LEGGA
                    |
                    v
          ANGULAR - NOTIFICACIONES
```

### Componentes principales

**NotificacionTimer.java**

Es el punto de entrada de la Azure Function.

- Implementa el Timer Trigger.
- Inicia automáticamente el proceso de revisión.
- Invoca a `NotificacionIntegracionService`.
- Registra el resultado de la ejecución.
- Registra los errores cuando ocurre una excepción.

**NotificacionIntegracionService.java**

Contiene la lógica de integración con los microservicios de LEGGA.

Sus responsabilidades son:

1. Obtener las variables de configuración.
2. Consultar documentos próximos a vencer en MS-Documentos.
3. Consultar documentos vencidos en MS-Documentos.
4. Procesar los documentos encontrados.
5. Construir las notificaciones.
6. Publicarlas en MS-Legajos mediante HTTP POST.

## 4. Funcionamiento del Timer Trigger

El proceso se ejecuta automáticamente utilizando una expresión CRON configurable mediante la variable:

`NOTIFICACIONES_CRON`

En el entorno de pruebas local se utiliza:

```text
0 */5 * * * *
```

Esta configuración ejecuta el proceso cada cinco minutos.

La periodicidad es configurable y no forma parte de una regla de negocio definitiva.

## 5. Reglas de detección de vencimientos

La implementación actual contempla dos situaciones:

### 5.1 Documentos próximos a vencer

Se consultan documentos cuya fecha de vencimiento se encuentra entre la fecha actual y los próximos dos días.

Tipo de notificación:

`DOCUMENTO_POR_VENCER`

### 5.2 Documentos vencidos

Se consultan documentos cuya fecha de vencimiento es anterior a la fecha actual.

Tipo de notificación:

`DOCUMENTO_VENCIDO`

### Consideraciones

- Solo se consideran documentos con estado `ASOCIADO`.
- Los documentos sin fecha de vencimiento (`NULL`) no generan alertas.
- Los documentos desvinculados no generan alertas.
- La ventana de dos días es una configuración inicial de prueba.
- La detección de legajos incompletos queda pendiente de la implementación funcional de F-09.

## 6. Integración con los microservicios

### MS-Documentos

La Function consume los siguientes endpoints:

**Documentos próximos a vencer**

```http
GET /api/documentos/vencimientos/proximos
```

Parámetros:

- `institucionId`
- `desde`
- `hasta`

**Documentos vencidos**

```http
GET /api/documentos/vencimientos/vencidos
```

Parámetros:

- `institucionId`
- `fecha`

Ambos endpoints devuelven documentos en formato JSON.

### MS-Legajos

Las notificaciones se publican mediante:

```http
POST /api/notificaciones/publicar
```

El cuerpo de la solicitud contiene:

- `institucionId`
- `tipo`
- `titulo`
- `mensaje`
- `entidadTipo`
- `entidadId`
- `metadata`
- `idempotencyKey`

La publicación genera una notificación compartida que queda almacenada en PostgreSQL.

## 7. Decisiones arquitectónicas

### 7.1 Modelo Broadcast/Pull

Se decidió implementar un modelo de publicación compartida.

La Function no distribuye notificaciones directamente a cada usuario.

En su lugar:

1. Detecta una situación que requiere atención.
2. Publica una notificación compartida.
3. MS-Legajos almacena la publicación.
4. Los usuarios consultan las notificaciones mediante el BFF.
5. LEGGA controla la identidad, institución, permisos y acceso.

**Principio arquitectónico:**

"No imponemos notificaciones. Publicamos disponibilidad y el usuario la consulta según sus permisos."

### 7.2 Separación de responsabilidades

La Function se encarga exclusivamente de la detección automática y publicación de alertas.

MS-Documentos es responsable de entregar la información de los documentos.

MS-Legajos administra las notificaciones y su persistencia.

El BFF mantiene la validación de identidad y permisos para las consultas de los usuarios.

Angular se encarga de visualizar las notificaciones.

### 7.3 Idempotencia

Se implementó una clave de idempotencia para evitar publicaciones duplicadas durante ejecuciones sucesivas del Timer.

Su estructura es:

```text
institucionId:documentoId:tipoNotificacion
```

Esto permite distinguir entre:

- `DOCUMENTO_POR_VENCER`
- `DOCUMENTO_VENCIDO`

Una misma ejecución posterior puede detectar nuevamente el documento sin generar otra publicación del mismo tipo.

### 7.4 Lectura individual

La lectura de las notificaciones es individual por usuario.

La publicación compartida no cambia cuando un usuario marca una notificación como leída.

El estado individual se almacena en:

`legajos.notificacion_destinatario`

De esta manera, un usuario no modifica el estado de lectura de los demás.

### 7.5 Alcance de la primera versión

Para esta implementación se decidió:

- No utilizar Event Grid.
- No implementar Outbox específico para F-12.
- No distribuir notificaciones mediante email, SMS o WhatsApp.
- No generar notificaciones por operaciones ordinarias.
- No duplicar el historial de auditoría de F-08.
- No implementar alertas de legajos incompletos hasta contar
