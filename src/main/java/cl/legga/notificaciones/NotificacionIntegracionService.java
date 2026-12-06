
package cl.legga.notificaciones;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Servicio de integración F-12.
 *
 * Consulta los vencimientos en MS-Documentos
 * y publica las alertas en MS-Legajos.
 */
public class NotificacionIntegracionService {

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public NotificacionIntegracionService() {
        this.httpClient = HttpClient.newHttpClient();
        this.objectMapper = new ObjectMapper();
    }

    /**
     * Ejecuta la revisión de documentos próximos a vencer
     * y documentos vencidos.
     */
    public int procesarNotificaciones() throws Exception {

        String documentosUrl = obtenerVariable("MS_DOCUMENTOS_URL");
        String legajosUrl = obtenerVariable("MS_LEGAJOS_URL");
        String institucionId = obtenerVariable("INSTITUCION_ID");

        LocalDate hoy = LocalDate.now();
        LocalDate limite = hoy.plusDays(2);

        int totalPublicadas = 0;

        // Consultar documentos próximos a vencer.
        String proximosUrl = documentosUrl
                + "/api/documentos/vencimientos/proximos"
                + "?institucionId=" + institucionId
                + "&desde=" + hoy
                + "&hasta=" + limite;

        JsonNode proximos = consultarDocumentos(proximosUrl);

        for (JsonNode documento : proximos) {
            publicarNotificacion(
                    legajosUrl,
                    institucionId,
                    documento,
                    "DOCUMENTO_POR_VENCER",
                    "Documento próximo a vencer");

            totalPublicadas++;
        }

        // Consultar documentos vencidos.
        String vencidosUrl = documentosUrl
                + "/api/documentos/vencimientos/vencidos"
                + "?institucionId=" + institucionId
                + "&fecha=" + hoy;

        JsonNode vencidos = consultarDocumentos(vencidosUrl);

        for (JsonNode documento : vencidos) {
            publicarNotificacion(
                    legajosUrl,
                    institucionId,
                    documento,
                    "DOCUMENTO_VENCIDO",
                    "Documento vencido");

            totalPublicadas++;
        }

        return totalPublicadas;
    }

    /**
     * Consulta una lista de documentos en MS-Documentos.
     */
    private JsonNode consultarDocumentos(String url) throws Exception {

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .GET()
                .build();

        HttpResponse<String> response = httpClient.send(
                request,
                HttpResponse.BodyHandlers.ofString());

        if (response.statusCode() != 200) {
            throw new IllegalStateException(
                    "Error consultando MS-Documentos. HTTP "
                            + response.statusCode()
                            + ": " + response.body());
        }

        return objectMapper.readTree(response.body());
    }

    /**
     * Publica una notificación compartida en MS-Legajos.
     * La idempotencia evita publicar nuevamente la misma alerta.
     */
    private void publicarNotificacion(
            String legajosUrl,
            String institucionId,
            JsonNode documento,
            String tipo,
            String titulo) throws Exception {

        String documentoId = documento.path("id").asText();
        String legajoId = documento.path("legajoId").asText();

        String nombre = documento.path("nombreVisible").asText();

        if (nombre.isBlank()) {
            nombre = documento.path("nombreOriginal").asText();
        }

        String fechaVencimiento = documento
                .path("fechaVencimiento")
                .asText();

        String mensaje = nombre + " - Fecha de vencimiento: "
                + fechaVencimiento;

        // Información adicional del documento.
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("legajoId", legajoId);
        metadata.put("fechaVencimiento", fechaVencimiento);
        metadata.put("nombreDocumento", nombre);

        // Clave única por institución, documento y tipo de alerta.
        String idempotencyKey = institucionId
                + ":" + documentoId
                + ":" + tipo;

        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("institucionId", institucionId);
        requestBody.put("tipo", tipo);
        requestBody.put("titulo", titulo);
        requestBody.put("mensaje", mensaje);
        requestBody.put("entidadTipo", "DOCUMENTO");
        requestBody.put("entidadId", documentoId);
        requestBody.put("metadata", objectMapper.writeValueAsString(metadata));
        requestBody.put("idempotencyKey", idempotencyKey);

        String json = objectMapper.writeValueAsString(requestBody);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(
                        legajosUrl + "/api/notificaciones/publicar"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();

        HttpResponse<String> response = httpClient.send(
                request,
                HttpResponse.BodyHandlers.ofString());

        if (response.statusCode() != 201) {
            throw new IllegalStateException(
                    "Error publicando notificación en MS-Legajos. HTTP "
                            + response.statusCode()
                            + ": " + response.body());
        }
    }

    /**
     * Obtiene y valida una variable de entorno.
     */
    private String obtenerVariable(String nombre) {

        String valor = System.getenv(nombre);

        if (valor == null || valor.isBlank()) {
            throw new IllegalStateException(
                    "No está configurada la variable: " + nombre);
        }

        return valor.replaceAll("/+$", "");
    }
}
