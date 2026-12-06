
package cl.legga.notificaciones;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Servicio de integracion F-12.
 *
 * Consulta los vencimientos directamente en documentos_db
 * y publica las notificaciones directamente en legajos_db.
 */
public class NotificacionIntegracionService {

        private final ObjectMapper objectMapper;

        private static final ZoneId ZONA_HORARIA = ZoneId.of("America/Santiago");

        public NotificacionIntegracionService() {
                this.objectMapper = new ObjectMapper();
        }

        /**
         * Ejecuta la revision de documentos proximos a vencer
         * y documentos vencidos.
         */
        public int procesarNotificaciones() throws Exception {

                String institucionId = obtenerVariable("INSTITUCION_ID");

                // Bases de datos independientes.
                String databaseDocumentos = obtenerVariable("PGDATABASE_DOCUMENTOS");

                String databaseLegajos = obtenerVariable("PGDATABASE_LEGAJOS");

                LocalDate hoy = LocalDate.now(ZONA_HORARIA);
                LocalDate limite = hoy.plusDays(2);

                int totalPublicadas = 0;

                // Abrir conexiones JDBC a ambas bases de datos.
                try (
                                Connection conexionDocumentos = obtenerConexion(databaseDocumentos);

                                Connection conexionLegajos = obtenerConexion(databaseLegajos)) {

                        // Consultar documentos proximos a vencer.
                        totalPublicadas += procesarDocumentos(
                                        conexionDocumentos,
                                        conexionLegajos,
                                        institucionId,
                                        hoy,
                                        limite,
                                        true);

                        // Consultar documentos vencidos.
                        totalPublicadas += procesarDocumentos(
                                        conexionDocumentos,
                                        conexionLegajos,
                                        institucionId,
                                        hoy,
                                        hoy,
                                        false);
                }

                return totalPublicadas;
        }

        /**
         * Consulta documentos segun su fecha de vencimiento
         * y genera las notificaciones correspondientes.
         */
        private int procesarDocumentos(
                        Connection conexionDocumentos,
                        Connection conexionLegajos,
                        String institucionId,
                        LocalDate desde,
                        LocalDate hasta,
                        boolean proximos) throws Exception {

                String sql;

                if (proximos) {
                        sql = """
                                        SELECT id, legajo_id, nombre_visible,
                                               nombre_original, fecha_vencimiento
                                        FROM documentos.documento
                                        WHERE institucion_id = ?
                                          AND estado = 'ASOCIADO'
                                          AND fecha_vencimiento BETWEEN ? AND ?
                                        """;
                } else {
                        sql = """
                                        SELECT id, legajo_id, nombre_visible,
                                               nombre_original, fecha_vencimiento
                                        FROM documentos.documento
                                        WHERE institucion_id = ?
                                          AND estado = 'ASOCIADO'
                                          AND fecha_vencimiento < ?
                                        """;
                }

                int totalPublicadas = 0;

                try (PreparedStatement statement = conexionDocumentos.prepareStatement(sql)) {

                        statement.setObject(
                                        1,
                                        UUID.fromString(institucionId));

                        if (proximos) {
                                statement.setObject(2, desde);
                                statement.setObject(3, hasta);
                        } else {
                                statement.setObject(2, hasta);
                        }

                        try (ResultSet resultado = statement.executeQuery()) {

                                while (resultado.next()) {

                                        UUID documentoId = resultado.getObject("id", UUID.class);

                                        UUID legajoId = resultado.getObject("legajo_id", UUID.class);

                                        String nombre = resultado.getString("nombre_visible");

                                        if (nombre == null || nombre.isBlank()) {
                                                nombre = resultado.getString("nombre_original");
                                        }

                                        LocalDate fechaVencimiento = resultado.getObject(
                                                        "fecha_vencimiento",
                                                        LocalDate.class);

                                        String tipo = proximos
                                                        ? "DOCUMENTO_POR_VENCER"
                                                        : "DOCUMENTO_VENCIDO";

                                        String titulo = proximos
                                                        ? "Documento proximo a vencer"
                                                        : "Documento vencido";

                                        boolean insertada = publicarNotificacion(
                                                        conexionLegajos,
                                                        institucionId,
                                                        documentoId,
                                                        legajoId,
                                                        nombre,
                                                        fechaVencimiento,
                                                        tipo,
                                                        titulo);

                                        if (insertada) {
                                                totalPublicadas++;
                                        }
                                }
                        }
                }

                return totalPublicadas;
        }

        /**
         * Inserta una notificacion compartida directamente
         * en legajos.notificacion.
         *
         * La clave de idempotencia evita duplicados.
         *
         * @return true si se inserto; false si ya existia.
         */
        private boolean publicarNotificacion(
                        Connection conexion,
                        String institucionId,
                        UUID documentoId,
                        UUID legajoId,
                        String nombre,
                        LocalDate fechaVencimiento,
                        String tipo,
                        String titulo) throws Exception {

                String mensaje = nombre
                                + " - Fecha de vencimiento: "
                                + fechaVencimiento;

                // Informacion adicional del documento.
                Map<String, Object> metadata = new LinkedHashMap<>();
                metadata.put("legajoId", legajoId);

                // Convertir LocalDate a String para que Jackson pueda serializarlo.
                metadata.put(
                                "fechaVencimiento",
                                fechaVencimiento.toString());

                metadata.put("nombreDocumento", nombre);

                String metadataJson = objectMapper.writeValueAsString(metadata);

                // Clave unica por institucion, documento y tipo de alerta.
                String idempotencyKey = institucionId
                                + ":" + documentoId
                                + ":" + tipo;

                String sql = """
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
                                RETURNING id
                                """;

                try (PreparedStatement statement = conexion.prepareStatement(sql)) {

                        statement.setObject(
                                        1,
                                        UUID.fromString(institucionId));

                        statement.setString(2, tipo);
                        statement.setString(3, titulo);
                        statement.setString(4, mensaje);
                        statement.setString(5, "DOCUMENTO");
                        statement.setObject(6, documentoId);
                        statement.setString(7, metadataJson);
                        statement.setString(8, idempotencyKey);

                        try (ResultSet resultado = statement.executeQuery()) {
                                return resultado.next();
                        }
                }
        }

        /**
         * Crea una conexion JDBC a la base de datos indicada.
         */
        private Connection obtenerConexion(String database)
                        throws SQLException {

                String host = obtenerVariable("PGHOST");
                String port = obtenerVariable("PGPORT");
                String usuario = obtenerVariable("PGUSER");
                String password = obtenerVariable("PGPASSWORD");
                String sslMode = obtenerVariable("PGSSLMODE");

                String jdbcUrl = String.format(
                                "jdbc:postgresql://%s:%s/%s?sslmode=%s",
                                host,
                                port,
                                database,
                                sslMode);

                return DriverManager.getConnection(
                                jdbcUrl,
                                usuario,
                                password);
        }

        /**
         * Obtiene y valida una variable de entorno.
         */
        private String obtenerVariable(String nombre) {

                String valor = System.getenv(nombre);

                if (valor == null || valor.isBlank()) {
                        throw new IllegalStateException(
                                        "No esta configurada la variable: " + nombre);
                }

                return valor.trim();
        }
}
