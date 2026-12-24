package com.nx036.dropshipping.messaging.application.usecase.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nx036.dropshipping.messaging.application.chat.ChatAnswer;
import com.nx036.dropshipping.messaging.application.chat.ChatContext;
import com.nx036.dropshipping.messaging.application.chat.ChatTool;
import com.nx036.dropshipping.messaging.application.chat.PolicyCatalog;
import com.nx036.dropshipping.messaging.infrastructure.integration.chat.ChatMessage;
import com.nx036.dropshipping.messaging.infrastructure.integration.chat.ChatProvider;
import com.nx036.dropshipping.messaging.infrastructure.integration.chat.ChatProviderException;
import com.nx036.dropshipping.messaging.infrastructure.integration.chat.ChatReply;
import com.nx036.dropshipping.messaging.infrastructure.integration.chat.ChatRole;
import com.nx036.dropshipping.messaging.infrastructure.integration.chat.ChatToolCall;
import com.nx036.dropshipping.messaging.infrastructure.integration.chat.ChatToolSpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatUseCaseImplTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private StringRedisTemplate redis;
    private ValueOperations<String, String> values;
    private final ChatContext context = new ChatContext(null, "es");

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = Mockito.mock(StringRedisTemplate.class);
        values = Mockito.mock(ValueOperations.class);
        Mockito.when(redis.opsForValue()).thenReturn(values);
    }

    private ChatUseCaseImpl useCase(ChatProvider provider, List<ChatTool> tools) {
        ChatUseCaseImpl impl = new ChatUseCaseImpl(provider, tools, redis, mapper, new PolicyCatalog());
        ReflectionTestUtils.setField(impl, "maxToolRounds", 3);
        ReflectionTestUtils.setField(impl, "historyTtlMinutes", 60);
        ReflectionTestUtils.setField(impl, "dailyLimitPerUser", 100);
        ReflectionTestUtils.setField(impl, "dailyLimitGlobal", 5000);
        return impl;
    }

    /** Proveedor de mentira que va soltando respuestas preparadas. */
    private static class FakeProvider implements ChatProvider {
        private final List<ChatReply> dash = new ArrayList<>();
        private final List<List<ChatMessage>> received = new ArrayList<>();
        private boolean available = true;
        private RuntimeException failure;

        @Override
        public String name() {
            return "falso";
        }

        @Override
        public boolean available() {
            return available;
        }

        @Override
        public ChatReply reply(List<ChatMessage> messages, List<ChatToolSpec> tools) {
            received.add(List.copyOf(messages));
            if (failure != null) {
                throw failure;
            }
            return dash.isEmpty() ? new ChatReply("fin", List.of()) : dash.remove(0);
        }
    }

    /** Herramienta de mentira que devuelve dos productos. */
    private static class FakeTool implements ChatTool {
        private JsonNode receivedArguments;

        @Override
        public ChatToolSpec spec() {
            return new ChatToolSpec("buscar_productos", "busca", "{\"type\":\"object\"}");
        }

        @Override
        public String execute(JsonNode arguments, ChatContext context) {
            this.receivedArguments = arguments;
            return "{\"items\":[{\"slug\":\"zapatilla-runner\",\"titulo\":\"Zapatilla Runner\"},{\"slug\":\"bota-trail\",\"titulo\":\"Bota Trail\"}]}";
        }
    }

    @Test
    @DisplayName("Con el cupo diario agotado se avisa del motivo, sin llamar al modelo")
    void quotaExhausted() {
        FakeProvider supplier = new FakeProvider();
        Mockito.when(values.increment(Mockito.startsWith("chat:cupo:global:"))).thenReturn(9_999L);

        ChatAnswer answer = useCase(supplier, List.of()).ask(null, "hola", context);

        assertTrue(answer.degraded());
        assertEquals("QUOTA", answer.reason());
        // Lo importante: no se ha gastado ni un token en el proveedor.
        assertTrue(supplier.received.isEmpty());
    }

    @Test
    @DisplayName("El cupo de una cuenta agotado no apaga el asistente para las demás")
    void perAccountQuota() {
        FakeProvider supplier = new FakeProvider();
        Mockito.when(values.increment(Mockito.startsWith("chat:cupo:global:"))).thenReturn(10L);
        Mockito.when(values.increment(Mockito.startsWith("chat:cupo:user:"))).thenReturn(101L);

        ChatAnswer answer = useCase(supplier, List.of()).ask(null, "hola",
                new ChatContext(java.util.UUID.randomUUID(), "es"));

        assertEquals("QUOTA", answer.reason());
        assertTrue(supplier.received.isEmpty());
    }

    @Test
    @DisplayName("Si Redis no responde se sigue atendiendo: el contador no puede tumbar la tienda")
    void redisDownDoesNotBlock() {
        FakeProvider supplier = new FakeProvider();
        supplier.dash.add(new ChatReply("Aquí estoy", List.of()));
        Mockito.when(values.increment(Mockito.anyString())).thenThrow(new RuntimeException("redis caído"));

        ChatAnswer answer = useCase(supplier, List.of()).ask(null, "hola", context);

        assertEquals("Aquí estoy", answer.reply());
        assertEquals("OK", answer.reason());
    }

    @Test
    @DisplayName("La conversación de otra persona no se lee aunque se conozca su identificador")
    void anotherUsersConversation() {
        java.util.UUID ana = java.util.UUID.randomUUID();
        java.util.UUID beto = java.util.UUID.randomUUID();
        // Lo que Ana tiene guardado en SU conversación.
        Mockito.when(values.get("chat:conv:" + ana + ":conv-secreta"))
                .thenReturn("[{\"r\":\"user\",\"c\":\"mi pedido NX-777\"}]");
        FakeProvider supplier = new FakeProvider();
        supplier.dash.add(new ChatReply("Hola", List.of()));

        // Beto pide esa misma conversación por su identificador.
        useCase(supplier, List.of()).ask("conv-secreta", "¿qué decíamos?", new ChatContext(beto, "es"));

        // No hereda nada: solo el turno del sistema y su propia pregunta.
        List<ChatMessage> sent = supplier.received.get(0);
        assertEquals(2, sent.size());
        assertEquals(ChatRole.SYSTEM, sent.get(0).role());
        assertEquals("¿qué decíamos?", sent.get(1).content());
    }

    @Test
    @DisplayName("Sin proveedor disponible se responde degradado, sin texto inventado")
    void providerUnavailable() {
        FakeProvider supplier = new FakeProvider();
        supplier.available = false;

        ChatAnswer answer = useCase(supplier, List.of()).ask(null, "hola", context);

        assertTrue(answer.degraded());
        assertNull(answer.reply());
        assertNotNull(answer.conversationId());
    }

    @Test
    @DisplayName("Una respuesta directa se devuelve y la conversación queda identificada")
    void directReply() {
        FakeProvider supplier = new FakeProvider();
        supplier.dash.add(new ChatReply("Buenos días", List.of()));

        ChatAnswer answer = useCase(supplier, List.of()).ask(null, "hola", context);

        assertFalse(answer.degraded());
        assertEquals("Buenos días", answer.reply());
        assertNotNull(answer.conversationId());
        // El primer turno enviado al modelo es SIEMPRE el del sistema.
        assertEquals(ChatRole.SYSTEM, supplier.received.get(0).get(0).role());
        // El tipo va explícito: ValueOperations.set tiene dos sobrecargas de tres argumentos
        // (Duration y Consumer) y un any() suelto no sabe a cuál se refiere.
        Mockito.verify(values).set(Mockito.startsWith("chat:conv:"), Mockito.anyString(),
                Mockito.any(java.time.Duration.class));
    }

    @Test
    @DisplayName("Cuando el modelo pide una herramienta, se ejecuta y se recogen los productos")
    void executesTool() {
        FakeProvider supplier = new FakeProvider();
        supplier.dash.add(new ChatReply(null,
                List.of(new ChatToolCall("call_1", "buscar_productos", "{\"consulta\":\"zapatillas\"}"))));
        supplier.dash.add(new ChatReply("He encontrado dos.", List.of()));
        FakeTool tool = new FakeTool();

        ChatAnswer answer = useCase(supplier, List.of(tool)).ask(null, "busco zapatillas", context);

        assertEquals("He encontrado dos.", answer.reply());
        assertEquals(2, answer.products().size());
        assertEquals("zapatilla-runner", answer.products().get(0).slug());
        assertEquals("Zapatilla Runner", answer.products().get(0).title());
        assertEquals("zapatillas", tool.receivedArguments.path("consulta").asText());
        // La segunda vuelta lleva el resultado de la herramienta con su identificador.
        List<ChatMessage> second = supplier.received.get(1);
        assertEquals(ChatRole.TOOL, second.get(second.size() - 1).role());
        assertEquals("call_1", second.get(second.size() - 1).toolCallId());
    }

    @Test
    @DisplayName("Una herramienta que el modelo se inventa no rompe la conversación")
    void unknownTool() {
        FakeProvider supplier = new FakeProvider();
        supplier.dash.add(new ChatReply(null, List.of(new ChatToolCall("call_1", "herramienta_que_no_existe", "{}"))));
        supplier.dash.add(new ChatReply("Disculpa, no puedo con eso.", List.of()));

        ChatAnswer answer = useCase(supplier, List.of(new FakeTool())).ask(null, "haz algo", context);

        assertEquals("Disculpa, no puedo con eso.", answer.reply());
        assertFalse(answer.degraded());
    }

    @Test
    @DisplayName("Si el motor falla se degrada en vez de devolver un error a quien está comprando")
    void engineFailures() {
        FakeProvider supplier = new FakeProvider();
        supplier.failure = new ChatProviderException("502 del proveedor");

        ChatAnswer answer = useCase(supplier, List.of()).ask("conv-1", "hola", context);

        assertTrue(answer.degraded());
        assertNull(answer.reply());
        assertEquals("conv-1", answer.conversationId());
    }

    @Test
    @DisplayName("El historial guardado en Redis se recupera en el turno siguiente")
    void recoversHistory() {
        Mockito.when(values.get("chat:conv:anon:conv-1"))
                .thenReturn("[{\"r\":\"user\",\"c\":\"tenéis zapatillas\"},{\"r\":\"assistant\",\"c\":\"sí\"}]");
        FakeProvider supplier = new FakeProvider();
        supplier.dash.add(new ChatReply("Del 39 al 45.", List.of()));

        useCase(supplier, List.of()).ask("conv-1", "¿y tallas?", context);

        List<ChatMessage> sent = supplier.received.get(0);
        // sistema + dos turnos del historial + la pregunta nueva
        assertEquals(4, sent.size());
        assertEquals("tenéis zapatillas", sent.get(1).content());
        assertEquals(ChatRole.ASSISTANT, sent.get(2).role());
    }
}
