package com.natal.caixinha;

import com.natal.caixinha.caixinha.CaixinhaService;
import com.natal.caixinha.caixinha.CaixinhaService.SituacaoPessoa;
import com.natal.caixinha.caixinha.DescontoNovembroService;
import com.natal.caixinha.caixinha.FamiliaService;
import com.natal.caixinha.cronograma.CronogramaService;
import com.natal.caixinha.desistencia.DesistenciaService;
import com.natal.caixinha.lancamento.DadosLancamento;
import com.natal.caixinha.lancamento.LancamentoService;
import com.natal.caixinha.lancamento.TipoLancamento;
import com.natal.caixinha.lembrete.LembreteService;
import com.natal.caixinha.orcamento.Categoria;
import com.natal.caixinha.orcamento.OrcamentoService;
import com.natal.caixinha.orcamento.OrcamentoService.DadosItem;
import com.natal.caixinha.pessoa.DadosPessoa;
import com.natal.caixinha.pessoa.Pessoa;
import com.natal.caixinha.pessoa.PessoaRepository;
import com.natal.caixinha.pessoa.PessoaService;
import com.natal.caixinha.prestacao.OpcaoSobra;
import com.natal.caixinha.prestacao.PrestacaoService;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Critério de pronto da Fase 7: o ano inteiro da caixinha num PostgreSQL de verdade, com os mesmos serviços do app,
 * e o saldo final fechando em R$ 0,00.
 * <p>
 * Roteiro: orçamento e cota fixada em dez/2026; depósitos mensais (um deles pelo "pagamento da família");
 * desistência em março (antes de pagar o lugar); entrada tardia em abril; data da festa e aluguel pago em junho;
 * acréscimo de quem entrou tarde em julho; rendimento; desconto de novembro em outubro; compras em dezembro;
 * festa em 20/12, escolha da sobra pelas famílias e lançamento de todas as partes depois do prazo.
 */
@SpringBootTest
@Import(RelogioAjustavel.class)
class AnoInteiroPontaAPontaTest {

    static final EmbeddedPostgres POSTGRES;

    static {
        try {
            POSTGRES = EmbeddedPostgres.start();
        } catch (IOException e) {
            throw new IllegalStateException("Não consegui subir o PostgreSQL embutido", e);
        }
    }

    @DynamicPropertySource
    static void banco(DynamicPropertyRegistry registro) {
        registro.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl("postgres", "postgres"));
        registro.add("spring.datasource.username", () -> "postgres");
        registro.add("spring.datasource.password", () -> "");
        registro.add("app.admin.senha", () -> "senha-de-teste-123");
    }

    @AfterAll
    static void parar() throws IOException {
        POSTGRES.close();
    }

    @Autowired
    RelogioAjustavel.Ajustavel relogio;
    @Autowired
    OrcamentoService orcamento;
    @Autowired
    CaixinhaService caixinha;
    @Autowired
    FamiliaService familias;
    @Autowired
    LancamentoService lancamentos;
    @Autowired
    PessoaService pessoaService;
    @Autowired
    PessoaRepository pessoas;
    @Autowired
    DesistenciaService desistencias;
    @Autowired
    CronogramaService cronograma;
    @Autowired
    DescontoNovembroService descontos;
    @Autowired
    LembreteService lembretes;
    @Autowired
    PrestacaoService prestacao;

    Pessoa pessoa(String nome) {
        return pessoas.findAll().stream().filter(p -> p.getNome().equals(nome)).findFirst().orElseThrow();
    }

    void hoje(int ano, int mes, int dia) {
        relogio.para(LocalDate.of(ano, mes, dia));
    }

    /** Cada pagante ativo deposita o que falta para ficar em dia (a família de Adulto 1 paga num PIX só). */
    void todosPagamOMes(LocalDate data) {
        Long a1 = pessoa("Adulto 1").getId();
        BigDecimal pixDaFamilia = familias.daFamilia(a1).valorPix();
        if (pixDaFamilia.signum() > 0) {
            lancamentos.registrarPagamentoDaFamilia(a1, pixDaFamilia, data,
                    familias.sugerirDivisao(a1, pixDaFamilia));
        }
        for (SituacaoPessoa sp : caixinha.resumo().situacoes()) {
            Pessoa p = sp.pessoa();
            boolean daFamiliaDeA1 = p.getId().equals(a1)
                    || (p.getResponsavel() != null && p.getResponsavel().getId().equals(a1));
            BigDecimal valor = sp.situacao().valorParaFicarEmDia();
            if (!daFamiliaDeA1 && valor.signum() > 0) {
                lancamentos.registrar(new DadosLancamento(TipoLancamento.DEPOSITO, p.getId(), valor, data,
                        null, null, null));
            }
        }
    }

    static void valor(String esperado, BigDecimal real) {
        assertEquals(0, new BigDecimal(esperado).compareTo(real), "esperado " + esperado + ", veio " + real);
    }

    @Test
    void oAnoInteiroFechaComSaldoZero() {
        // ---------------------------------------------------------------- nov/dez 2026: orçamento e cota
        hoje(2026, 11, 20);
        orcamento.salvar(null, new DadosItem(Categoria.ALUGUEL, "Casa (Airbnb)", new BigDecimal("6000"), null));
        orcamento.salvar(null, new DadosItem(Categoria.COMIDA, "Ceia e churrasco", new BigDecimal("4400"), null));
        hoje(2026, 12, 20);
        assertEquals(0, new BigDecimal("92").compareTo(caixinha.fixarCota()));

        // ---------------------------------------------------------------- jan a mar: depósitos
        for (int mes = 1; mes <= 3; mes++) {
            hoje(2027, mes, 5);
            todosPagamOMes(LocalDate.of(2027, mes, 5));
        }
        assertTrue(caixinha.resumo().situacoes().stream().allMatch(s -> s.situacao().emDia()));

        // ---------------------------------------------------------------- 15/03: desistência antes de pagar o lugar
        hoje(2027, 3, 15);
        Long desistente = pessoa("Adulto 11").getId();
        var sugestao = desistencias.sugerir(desistente, false);
        valor("276", sugestao.sugerido()); // lugar ainda não pago: devolve tudo
        desistencias.confirmar(desistente, sugestao.sugerido(), LocalDate.of(2027, 3, 15));

        // ---------------------------------------------------------------- abril: entrada tardia (paga os meses fechados)
        hoje(2027, 4, 1);
        pessoaService.criar(new DadosPessoa("Pessoa Nova", "", BigDecimal.ONE, null, LocalDate.of(2027, 4, 1), true, null));
        for (int mes = 4; mes <= 6; mes++) {
            hoje(2027, mes, 5);
            todosPagamOMes(LocalDate.of(2027, mes, 5));
        }

        // ---------------------------------------------------------------- junho: data da festa e lugar pago
        hoje(2027, 6, 10);
        cronograma.definirDataFesta(LocalDate.of(2027, 12, 20));
        assertTrue(cronograma.visao().verificacao().orElseThrow().cobre(), "deve dar para pagar o lugar em junho");
        lancamentos.registrar(new DadosLancamento(TipoLancamento.GASTO, null, new BigDecimal("6000"),
                LocalDate.of(2027, 6, 10), "Airbnb", Categoria.ALUGUEL, null));
        assertTrue(cronograma.lugarPago());

        // ---------------------------------------------------------------- julho: acréscimo do anfitrião (dividido)
        hoje(2027, 7, 2);
        pessoaService.definirAcrescimo(pessoa("Pessoa Nova").getId(), new BigDecimal("150"));
        for (int mes = 7; mes <= 10; mes++) {
            hoje(2027, mes, 5);
            todosPagamOMes(LocalDate.of(2027, mes, 5));
        }
        hoje(2027, 9, 30);
        lancamentos.registrar(new DadosLancamento(TipoLancamento.RENDIMENTO, null, new BigDecimal("31.47"),
                LocalDate.of(2027, 9, 30), "Rendimento da poupança", null, null));

        // ---------------------------------------------------------------- outubro: desconto de novembro
        hoje(2027, 10, 15);
        BigDecimal desconto = descontos.confirmar();
        assertTrue(desconto.signum() >= 0);

        // ---------------------------------------------------------------- novembro: último depósito (com desconto)
        hoje(2027, 11, 1);
        String grupo = lembretes.cartaoGrupo("https://caixinha.test").orElseThrow().texto();
        if (desconto.signum() > 0) {
            assertTrue(grupo.contains("de desconto (presente do amigo secreto 🎁)"), grupo);
        }
        hoje(2027, 11, 5);
        todosPagamOMes(LocalDate.of(2027, 11, 5));
        assertTrue(caixinha.resumo().situacoes().stream().allMatch(s -> s.situacao().cotaDoMesPaga()),
                "todos pagaram tudo");
        assertEquals(YearMonth.of(2027, 11), caixinha.resumo().mesAtual());

        // ---------------------------------------------------------------- dezembro: compras e festa
        hoje(2027, 12, 18);
        lancamentos.registrar(new DadosLancamento(TipoLancamento.GASTO, null, new BigDecimal("4123.90"),
                LocalDate.of(2027, 12, 18), "Mercado da festa", Categoria.COMIDA, null));

        // ---------------------------------------------------------------- 22/12: as famílias escolhem
        hoje(2027, 12, 22);
        var contas = prestacao.visao();
        assertTrue(contas.disponivel());
        assertTrue(contas.sobra().signum() > 0, "sobrou dinheiro: " + contas.sobra());
        BigDecimal somaDasPartes = contas.linhas().stream().map(l -> l.parte()).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(0, contas.sobra().compareTo(somaDasPartes), "as partes somam exatamente a sobra");
        valor(contas.sobra().toPlainString(), caixinha.resumo().saldo()); // nada lançado ainda: saldo = sobra
        prestacao.escolherPelaFamilia(pessoa("Adulto 1").getId(), OpcaoSobra.DEVOLVER);
        prestacao.escolherPelaFamilia(pessoa("Adulto 2").getId(), OpcaoSobra.CREDITO);
        // quem desistiu não vai no ano que vem: o organizador marca devolver
        prestacao.definirEscolha(desistente, OpcaoSobra.DEVOLVER);

        // ---------------------------------------------------------------- 28/12: lançar todas as partes
        hoje(2027, 12, 28);
        for (var l : prestacao.visao().linhas()) {
            if (l.parte().signum() > 0) {
                prestacao.lancar(l.pessoa().getId());
            }
        }

        // ---------------------------------------------------------------- o critério de pronto
        valor("0", prestacao.visao().saldo());
        valor("0", caixinha.resumo().saldo());
        assertTrue(prestacao.visao().linhas().stream().allMatch(l -> l.lancado() || l.parte().signum() == 0));
        // ninguém passa a "dever" depois de receber a sobra
        assertTrue(caixinha.resumo().situacoes().stream().allMatch(s -> s.situacao().emDia()));
        assertTrue(prestacao.csvCreditos().contains("Adulto 2;"));
    }
}
