
package cl.legga.notificaciones;

import com.microsoft.azure.functions.ExecutionContext;
import com.microsoft.azure.functions.annotation.FunctionName;
import com.microsoft.azure.functions.annotation.TimerTrigger;

/**
 * Disparador automático del proceso de notificaciones F-12.
 */
public class NotificacionTimer {

    private final NotificacionIntegracionService integracionService = new NotificacionIntegracionService();

    @FunctionName("NotificacionTimer")
    public void ejecutar(
            @TimerTrigger(name = "timerInfo", schedule = "%NOTIFICACIONES_CRON%") String timerInfo,
            ExecutionContext context) {

        context.getLogger().info(
                "F-12: Iniciando revisión de vencimientos.");

        try {
            int total = integracionService.procesarNotificaciones();

            context.getLogger().info(
                    "F-12: Proceso finalizado. Alertas procesadas: " + total);

        } catch (Exception e) {
            context.getLogger().severe(
                    "F-12: Error al procesar notificaciones: "
                            + e.getMessage());

            throw new RuntimeException(
                    "Error ejecutando proceso F-12", e);
        }
    }
}
