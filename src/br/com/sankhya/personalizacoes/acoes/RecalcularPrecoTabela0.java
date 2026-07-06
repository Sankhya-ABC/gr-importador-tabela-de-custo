package br.com.sankhya.personalizacoes.acoes;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;

import org.springframework.jdbc.support.JdbcUtils;

import br.com.sankhya.extensions.actionbutton.AcaoRotinaJava;
import br.com.sankhya.extensions.actionbutton.ContextoAcao;
import br.com.sankhya.jape.EntityFacade;
import br.com.sankhya.jape.core.JapeSession;
import br.com.sankhya.jape.core.JapeSession.SessionHandle;
import br.com.sankhya.jape.dao.JdbcWrapper;
import br.com.sankhya.jape.vo.DynamicVO;
import br.com.sankhya.jape.wrapper.JapeFactory;
import br.com.sankhya.jape.wrapper.JapeWrapper;
import br.com.sankhya.modelcore.MGEModelException;
import br.com.sankhya.modelcore.util.EntityFacadeFactory;

public class RecalcularPrecoTabela0 implements AcaoRotinaJava {

    @Override
    public void doAction(ContextoAcao ctx) throws Exception {

        SessionHandle hnd = null;
        JdbcWrapper jdbc = null;

        try {
            hnd = JapeSession.open();

            EntityFacade dwf = EntityFacadeFactory.getDWFFacade();
            jdbc = dwf.getJdbcWrapper();
            jdbc.openSession();

            Timestamp dtVigor = null;
            Timestamp dtAlter = null;

            Object pDtVigor = ctx.getParam("DTVIGOR");
            Object pDtAlter = ctx.getParam("DHALTER");

            if (pDtVigor instanceof Timestamp) {
                dtVigor = (Timestamp) pDtVigor;
            }

            if (pDtAlter instanceof Timestamp) {
                dtAlter = (Timestamp) pDtAlter;
            }

            if (dtVigor == null) dtVigor = new Timestamp(System.currentTimeMillis());
            if (dtAlter == null) dtAlter = new Timestamp(System.currentTimeMillis());

            BigDecimal codtab = BigDecimal.ZERO;

            JapeWrapper tabPrecoDao = JapeFactory.dao("TabelaPreco");
            JapeWrapper excDao = JapeFactory.dao("Excecao");
            JapeWrapper produtoDAO = JapeFactory.dao("Produto");

            BigDecimal nutab = null; // 🔥 só define quando precisar

            int processados = 0;
            int ignorados = 0;

            // =========================================================
            // PRODUTOS QUE JÁ EXISTEM NA TABELA 0
            // =========================================================
            PreparedStatement ps = jdbc.getConnection().prepareStatement(
                "SELECT DISTINCT exc.CODPROD " +
                "FROM TGFEXC exc " +
                "INNER JOIN TGFTAB tab ON tab.NUTAB = exc.NUTAB " +
                "WHERE tab.CODTAB = 0"
            );

            ResultSet rs = ps.executeQuery();

            while (rs.next()) {

                BigDecimal codprod = rs.getBigDecimal("CODPROD");

                DynamicVO produtoVO = produtoDAO.findByPK(codprod);
                if (produtoVO == null) continue;

                // =====================================================
                // CUSTO
                // =====================================================
                BigDecimal custo = BigDecimal.ZERO;

                if ("S".equalsIgnoreCase(produtoVO.asString("AD_USAR_CUSTO_TAB"))) {

                    PreparedStatement psCusto = jdbc.getConnection().prepareStatement(
                        "SELECT SANKHYA.SNK_BUSCARPRECO(2, ?) AS CUSTO"
                    );
                    psCusto.setBigDecimal(1, codprod);

                    ResultSet rsCusto = psCusto.executeQuery();
                    if (rsCusto.next()) {
                        custo = nvl(rsCusto.getBigDecimal("CUSTO"));
                    }

                    JdbcUtils.closeResultSet(rsCusto);
                    psCusto.close();
                }

                if (custo.compareTo(BigDecimal.ZERO) == 0) {

                    PreparedStatement psCusto = jdbc.getConnection().prepareStatement(
                        "SELECT ISNULL(SANKHYA.OBTEMCUSTO(?, 'N',0,'N',0,'N','',GETDATE(),6),0) AS CUSTO"
                    );
                    psCusto.setBigDecimal(1, codprod);

                    ResultSet rsCusto = psCusto.executeQuery();
                    if (rsCusto.next()) {
                        custo = nvl(rsCusto.getBigDecimal("CUSTO"));
                    }

                    JdbcUtils.closeResultSet(rsCusto);
                    psCusto.close();
                }

                if (custo.compareTo(BigDecimal.ZERO) <= 0) continue;

                // =====================================================
                // CÁLCULO
                // =====================================================
                BigDecimal margem = nvl(produtoVO.asBigDecimal("MARGLUCRO"));

                BigDecimal icms = "A".equalsIgnoreCase(produtoVO.asString("TIPSUBST"))
                        ? BigDecimal.ZERO
                        : new BigDecimal("0.18");

                BigDecimal pisCofins = "TODOS".equalsIgnoreCase(produtoVO.asString("GRUPOPIS"))
                        ? new BigDecimal("0.0925")
                        : BigDecimal.ZERO;

                BigDecimal divisor = BigDecimal.ONE
                        .subtract(icms.add(BigDecimal.ONE.subtract(icms).multiply(pisCofins)))
                        .subtract(margem.divide(new BigDecimal("100"), 10, RoundingMode.HALF_UP));

                if (divisor.compareTo(BigDecimal.ZERO) == 0) continue;

                BigDecimal novoPreco = custo
                        .divide(divisor, 10, RoundingMode.HALF_UP)
                        .setScale(2, RoundingMode.HALF_UP);

                // =====================================================
                // PREÇO ATUAL
                // =====================================================
                PreparedStatement psPreco = jdbc.getConnection().prepareStatement(
                	    "SELECT TOP 1 E.VLRVENDA AS PRECO " +
                	    "FROM TGFEXC E " +
                	    "INNER JOIN TGFTAB T ON T.NUTAB = E.NUTAB " +
                	    "WHERE T.CODTAB = 0 " +
                	    "AND E.CODPROD = ? " +
                	    "AND T.DTVIGOR <= ? " +
                	    "ORDER BY T.DTVIGOR DESC"
                	);

                	psPreco.setBigDecimal(1, codprod);
                	psPreco.setTimestamp(2, dtVigor);

                ResultSet rsPreco = psPreco.executeQuery();

                BigDecimal precoAtual = BigDecimal.ZERO;
                if (rsPreco.next()) {
                    precoAtual = nvl(rsPreco.getBigDecimal("PRECO"));
                }

                JdbcUtils.closeResultSet(rsPreco);
                psPreco.close();

                if (precoAtual.setScale(2, RoundingMode.HALF_UP)
                        .compareTo(novoPreco) == 0) {
                    ignorados++;
                    continue;
                }

                // =====================================================
                // 🔥 AQUI É O PULO DO GATO
                // só resolve/cria TGFTAB se realmente precisar
                // =====================================================
                if (nutab == null) {

                    DynamicVO tabelaVO = tabPrecoDao.findOne(
                        "CODTAB = ? AND DTVIGOR = ?",
                        codtab, dtVigor
                    );

                    if (tabelaVO == null) {
                        tabelaVO = tabPrecoDao.create()
                                .set("DTVIGOR", dtVigor)
                                .set("CODTAB", codtab)
                                .set("CODTABORIG", codtab)
                                .set("DTALTER", dtAlter)
                                .save();
                    }

                    nutab = tabelaVO.asBigDecimal("NUTAB");
                }

                // =====================================================
                // INSERT / UPDATE
                // =====================================================
                DynamicVO itensTab = excDao.findOne(
                        "NUTAB = ? AND CODPROD = ? AND CODLOCAL = ? AND CONTROLE = ?",
                        nutab, codprod, BigDecimal.ZERO, ""
                );

                if (itensTab == null) {

                    excDao.create()
                            .set("NUTAB", nutab)
                            .set("CODPROD", codprod)
                            .set("CODLOCAL", BigDecimal.ZERO)
                            .set("CONTROLE", "")
                            .set("VLRVENDA", novoPreco)
                            .set("DHALTREG", dtAlter)
                            .set("CODUSUALTREG", ctx.getUsuarioLogado())
                            .save();

                } else {

                    excDao.prepareToUpdate(itensTab)
                            .set("VLRVENDA", novoPreco)
                            .set("DHALTREG", dtAlter)
                            .set("CODUSUALTREG", ctx.getUsuarioLogado())
                            .update();
                }

                processados++;
            }

            JdbcUtils.closeResultSet(rs);
            ps.close();

            ctx.setMensagemRetorno(
                "OK -> Processados: " + processados +
                " | Ignorados: " + ignorados
            );

        } catch (Exception e) {
            MGEModelException.throwMe(e);
        } finally {
            JdbcWrapper.closeSession(jdbc);
            JapeSession.close(hnd);
        }
    }

    private BigDecimal nvl(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}