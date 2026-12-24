package com.nx036.dropshipping.testsupport;

import java.util.List;

/**
 * Las líneas contratadas con los transportistas, tal como las siembra la migración v186.
 *
 * <p>Se repiten aquí a propósito: si la siembra cambia y esto no, las pruebas dejan de describir lo que está contratado, y
 * es mejor que eso se note.
 *
 * @param chapters capítulos arancelarios que admite; {@code null}, cualquiera
 */
public record ContractedLine(String carrier, String channel, String chapters, boolean battery) {

    public static final List<ContractedLine> ALL = List.of(
            new ContractedLine("YUNEXPRESS", "FZZXR", "61,62,6401,6402,6404,640520,65", false),
            new ContractedLine("YUNEXPRESS", "THPHR", null, false),
            new ContractedLine("YUNEXPRESS", "THZXR", null, true),
            new ContractedLine("YUNEXPRESS", "ZBZXRPH", null, false),
            new ContractedLine("YUNEXPRESS", "DHZXRPH", null, false),
            new ContractedLine("FOURPX", "S1427", "61,62,65,6302", false),
            new ContractedLine("FOURPX", "S5234", "61,62,65,6302", false),
            new ContractedLine("FOURPX", "S5537", "61,62,65,6302", false),
            new ContractedLine("FOURPX", "QC", null, false), new ContractedLine("FOURPX", "O5", null, false),
            new ContractedLine("FOURPX", "S5058", null, false), new ContractedLine("FOURPX", "S5554", null, false));
}
