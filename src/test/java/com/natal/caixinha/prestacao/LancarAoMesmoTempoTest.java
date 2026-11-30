package com.natal.caixinha.prestacao;

import com.natal.caixinha.RelogioAjustavel;
import com.natal.caixinha.caixinha.CaixinhaService;
import com.natal.caixinha.comum.RegraException;
import com.natal.caixinha.lancamento.DadosLancamento;
import com.natal.caixinha.lancamento.LancamentoRepository;
import com.natal.caixinha.lancamento.LancamentoService;
import com.natal.caixinha.lancamento.TipoLancamento;
import com.natal.caixinha.orcamento.Categoria;
import com.natal.caixinha.orcamento.OrcamentoService;
import com.natal.caixinha.orcamento.OrcamentoService.DadosItem;
import com.natal.caixinha.pessoa.PessoaRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Dois cliques ao mesmo tempo em "Lançar" (duas requisições simultâneas) não podem lançar a parte duas vezes.
 * Sem @Transactional, com banco próprio: cada chamada commita como no app de verdade.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:lancar-ao-mesmo-tempo;MODE=PostgreSQL;"
        + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
@Import(RelogioAjustavel.class)
class LancarAoMesmoTempoTest {

    @Autowired
    PrestacaoService prestacao;
    @Autowired
    RelogioAjustavel.Ajustavel relogio;
    @Autowired
    OrcamentoService orcamento;
    @Autowired
    CaixinhaService caixinha;
    @Autowired
    LancamentoService lancamentos;
    @Autowired
    LancamentoRepository lancamentoRepository;
    @Autowired
    PessoaRepository pessoas;

    @Test
    void doisCliquesAoMesmoTempoLancamUmaVezSo() throws Exception {
        relogio.para(LocalDate.of(2027, 3, 15));
        orcamento.salvar(null, new DadosItem(Categoria.ALUGUEL, "Casa", new BigDecimal("6000"), null));
        orcamento.salvar(null, new DadosItem(Categoria.COMIDA, "Ceia", new BigDecimal("4400"), null));
        caixinha.fixarCota();
        caixinha.definirDataFesta(LocalDate.of(2027, 12, 20));
        relogio.para(LocalDate.of(2027, 11, 30));
        Long a2 = pessoas.findAll().stream().filter(p -> p.getNome().equals("Adulto 2")).findFirst().orElseThrow().getId();
        Long a3 = pessoas.findAll().stream().filter(p -> p.getNome().equals("Adulto 3")).findFirst().orElseThrow().getId();
        lancamentos.registrar(new DadosLancamento(TipoLancamento.DEPOSITO, a2, new BigDecimal("1012"),
                LocalDate.of(2027, 11, 30), null, null, null));
        lancamentos.registrar(new DadosLancamento(TipoLancamento.DEPOSITO, a3, new BigDecimal("1012"),
                LocalDate.of(2027, 11, 30), null, null, null));
        relogio.para(LocalDate.of(2027, 12, 28));

        int vezes = 8;
        CountDownLatch largada = new CountDownLatch(1);
        AtomicInteger recusados = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(vezes);
        Future<?>[] tarefas = new Future<?>[vezes];
        for (int i = 0; i < vezes; i++) {
            tarefas[i] = pool.submit(() -> {
                largada.await();
                try {
                    prestacao.lancar(a2);
                } catch (RegraException e) {
                    recusados.incrementAndGet();
                }
                return null;
            });
        }
        largada.countDown();
        for (Future<?> t : tarefas) {
            t.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();

        long lancamentosDaSobra = lancamentoRepository.findAll().stream()
                .filter(l -> l.getPessoa() != null && l.getPessoa().getId().equals(a2) && l.daSobraDaFesta())
                .count();
        assertEquals(1, lancamentosDaSobra, "a parte foi lançada " + lancamentosDaSobra + " vezes");
        assertEquals(vezes - 1, recusados.get());
    }
}
