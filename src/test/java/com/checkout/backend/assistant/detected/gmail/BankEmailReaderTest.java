package com.checkout.backend.assistant.detected.gmail;

import com.checkout.backend.assistant.detected.gmail.BankEmailReader.Reading;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Que correos del banco son movimientos y como se leen. Remitentes, asuntos y cuerpos con el
 * formato real del BCP (06/11/2026), con nombres y numeros cambiados.
 */
class BankEmailReaderTest {

    private static final String BCP = "BCP Notificaciones <notificaciones@notificacionesbcp.com.pe>";
    private static final String FOOTER = """
            ¿No reconoces esta operación?
            Comunícate inmediatamente con nosotros al
            (01) 311-9898 anexo *911 para ayudarte a verificarla.
            El BCP nunca te solicitará datos confidenciales por correo, tales como tu clave de 4 dígitos.
            """;

    private static String card(String currency, String amount, String merchant, String type) {
        return """
                Hola Persona,
                Realizaste un consumo de %1$s %2$s con tu Tarjeta de %4$s BCP en %3$s.
                Por tu seguridad, te enviamos los datos de tu operación.
                Monto
                Total del consumo
                %1$s %2$s
                Datos de la operación
                Operación realizada
                Consumo Tarjeta de %4$s
                Fecha y hora
                05 de noviembre de 2026 07:00 PM
                Número de Tarjeta de %4$s
                ************1234
                Empresa
                %3$s
                Número de operación
                123456
                """.formatted(currency, amount, merchant, type) + FOOTER;
    }

    private static Reading read(String subject, String body) {
        return BankEmailReader.read(BCP, subject, body).orElseThrow();
    }

    @Test
    @DisplayName("Un consumo en dolares trae el comercio tal cual y queda marcado en dolares")
    void readsADollarPurchaseWithItsMerchant() {
        Reading r = read("Realizaste un consumo con tu Tarjeta de Crédito BCP - Servicio de Notificaciones BCP",
                card("$", "80.97", "Blizzard Entertainment", "Crédito"));

        assertThat(r.description()).isEqualTo("Blizzard Entertainment");
        assertThat(r.text()).isEqualTo("consumo 80.97 dolares con tarjeta");
    }

    @Test
    @DisplayName("Sin la pasarela delante y sin gritar: Rapyd*CINEPLANET es Cineplanet, SUCRE C13 es Sucre C13")
    void cleansGatewayAndCapitals() {
        assertThat(read("Realizaste un consumo con tu Tarjeta de Débito BCP", card("S/", "79.00", "Rapyd*CINEPLANET", "Débito")).description())
                .isEqualTo("Cineplanet");
        Reading sucre = read("Realizaste un consumo con tu Tarjeta de Crédito BCP", card("S/", "11.90", "SUCRE C13", "Crédito"));
        assertThat(sucre.description()).isEqualTo("Sucre C13");
        assertThat(sucre.text()).isEqualTo("consumo 11.90 con tarjeta");
    }

    @Test
    @DisplayName("Sin la linea Empresa, el comercio sale de la frase del consumo")
    void fallsBackToTheSentence() {
        assertThat(read("Realizaste un consumo con tu Tarjeta de Crédito BCP",
                "Realizaste un consumo de $ 12.99 con tu Tarjeta de Crédito BCP en Netflix.com.\nTotal del consumo\n$ 12.99").description())
                .isEqualTo("Netflix.com");
    }

    @Test
    @DisplayName("Una transferencia dice a quien se envio y cuenta el total cobrado, con la comision")
    void readsATransferWithItsTotal() {
        Reading r = read("Constancia de Transferencia a Otros Bancos - Servicio de Notificaciones BCP", """
                Hola Persona,
                Realizaste una transferencia de S/ 690.00 desde tu Clasica.
                Montos
                Monto enviado
                S/ 690.00
                Comisión
                S/ 4.80
                Total cobrado
                S/ 694.80
                Datos de la operación
                Operación realizada
                Transferencia a otros bancos
                Enviado a
                Juan Perez Q.
                **** 5678
                Banco destino
                Interbank
                """ + FOOTER);

        assertThat(r.description()).isEqualTo("Transferencia a Juan Perez Q");
        assertThat(r.text()).isEqualTo("transferencia 694.80");
    }

    @Test
    @DisplayName("El pie del correo nunca es el comercio ni trae el monto")
    void ignoresTheFooter() {
        assertThat(read("CONSTANCIA DE PAGO DE SERVICIO - BANCA MOVIL BCP",
                "Pagaste S/ 89.90\nEmpresa\nLUZ DEL SUR\n" + FOOTER + "S/ 1.00").description()).isEqualTo("Pago de Luz Del Sur");
    }

    @Test
    @DisplayName("Si no se encuentra el comercio, una descripcion generica y no el pie legal")
    void genericWhenNoMerchant() {
        assertThat(read("Realizaste un consumo con tu Tarjeta de Débito BCP", "Total del consumo\nS/ 15.00\n" + FOOTER).description())
                .isEqualTo("Consumo con tarjeta");
    }

    @Test
    @DisplayName("La publicidad del banco no entra, aunque traiga montos")
    void skipsBankAdvertising() {
        assertThat(BankEmailReader.read("BCP Comunica <bcpcomunica@email.bcp.com.pe>", "¡Gana uno de los iPhone 18 Pro Max!",
                "Participa con compras desde S/ 50.00")).isEmpty();
        assertThat(BankEmailReader.read("Novedades Scotiabank <novedades@scotiabank.com.pe>", "Visítanos en Nexo Inmobiliario",
                "Departamentos desde S/ 120,000")).isEmpty();
    }

    @Test
    @DisplayName("Pagar la propia tarjeta o retirar efectivo no son gastos")
    void skipsOwnCardPaymentsAndWithdrawals() {
        assertThat(BankEmailReader.read(BCP, "Constancia de Pago de Tarjeta de Crédito Propia - Servicio de Notificaciones BCP", "Monto: S/ 700.00")).isEmpty();
        assertThat(BankEmailReader.read(BCP, "Realizaste un retiro en un Agente BCP", "Monto: S/ 100.00")).isEmpty();
    }

    @Test
    @DisplayName("Montos con miles: 1,234.50 y 1.234,50 quedan como 1234.50")
    void normalizesThousands() {
        assertThat(BankEmailReader.normalizeAmount("1,234.50")).isEqualTo("1234.50");
        assertThat(BankEmailReader.normalizeAmount("1.234,50")).isEqualTo("1234.50");
        assertThat(BankEmailReader.normalizeAmount("20")).isEqualTo("20");
    }

    @Test
    @DisplayName("El HTML del correo se pasa a texto, con cada celda en su linea")
    void htmlToText() {
        String text = BankEmailReader.htmlToText(
                "<style>p{color:red}</style><table><tr><td>Empresa</td></tr><tr><td>Blizzard&nbsp;Entertainment</td></tr></table>");
        assertThat(text).doesNotContain("<").doesNotContain("color");
        assertThat(BankEmailReader.merchant(text)).contains("Blizzard Entertainment");
    }

    /** La constancia real del 28/11/2026 (datos personales cambiados), con cada valor en la linea de abajo. */
    private static final String SERVICE_STACKED = """
            Hola ARY FERNANDO,
            ¡Tu operación se realizó con éxito!
            Operación realizada:
            Pago de servicios
            Número de operación:
            00000000
            Fecha y hora:
            Sábado, 28 Noviembre 2026 - 07:47 A. M.
            Empresa:
            WIN INTERNET
            Servicio:
            01 PAGO SOLES
            Titular del servicio:
            XXXX XXXX
            Código de usuario:
            00000000
            Cuenta de origen:
            Tarjeta de crédito **** 0000
            Monto total:
            S/ 58.65
            Nº 1
            Doc. pago:
            SR11-00000000
            Vencimiento:
            28/11/2026
            Importe:
            S/ 58.65
            Cargo fijo:
            S/ 0.00
            Mora:
            S/ 0.00
            """;

    @Test
    @DisplayName("Constancia de pago de servicio del BCP: la empresa y el mes del recibo, sin el titular ni la tarjeta")
    void servicePayment() {
        String subject = "ENVIO AUTOMATICO - CONSTANCIA DE PAGO DE SERVICIO - BANCA MOVIL BCP";
        String from = "BCP Notificaciones <notificaciones@notificacionesbcp.com.pe>";
        Reading stacked = BankEmailReader.read(from, subject, SERVICE_STACKED).orElseThrow();
        assertThat(stacked.description()).isEqualTo("Pago de WIN Internet (noviembre 2026)");
        assertThat(stacked.text()).isEqualTo("pago de servicio 58.65");

        // El mismo correo con las etiquetas y los valores en una sola linea (como puede quedar el HTML).
        String inline = "Operación realizada: Pago de servicios Fecha y hora: Sábado, 28 Noviembre 2026 Empresa: SEDAPAL "
                + "Servicio: RECIBO DE AGUA Titular del servicio: XXXX XXXX Monto total: S/ 74.20 Vencimiento: 15/10/2026";
        Reading oneLine = BankEmailReader.read(from, subject, inline).orElseThrow();
        assertThat(oneLine.description()).isEqualTo("Pago de Sedapal · recibo de agua (octubre 2026)");
        assertThat(oneLine.description()).doesNotContain("XXXX");
    }
}
