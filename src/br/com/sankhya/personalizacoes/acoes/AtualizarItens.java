package br.com.sankhya.personalizacoes.acoes;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;

import org.springframework.jdbc.support.JdbcUtils;

import br.com.sankhya.extensions.actionbutton.AcaoRotinaJava;
import br.com.sankhya.extensions.actionbutton.ContextoAcao;
import br.com.sankhya.jape.EntityFacade;
import br.com.sankhya.jape.core.JapeSession;
import br.com.sankhya.jape.core.JapeSession.SessionHandle;
import br.com.sankhya.jape.dao.JdbcWrapper;
import br.com.sankhya.jape.sql.NativeSql;
import br.com.sankhya.jape.vo.DynamicVO;
import br.com.sankhya.jape.wrapper.JapeFactory;
import br.com.sankhya.jape.wrapper.JapeWrapper;
import br.com.sankhya.modelcore.MGEModelException;
import br.com.sankhya.modelcore.util.EntityFacadeFactory;

public class AtualizarItens implements AcaoRotinaJava {

    @Override
    public void doAction(ContextoAcao ctx) throws Exception {
        SessionHandle hnd = null;
        JdbcWrapper jdbc = null;
        NativeSql sql = null;
        ResultSet rset = null;

        try {
            hnd = JapeSession.open();
            hnd.setFindersMaxRows(-1);

            EntityFacade dwf = EntityFacadeFactory.getDWFFacade();
            jdbc = dwf.getJdbcWrapper();
            jdbc.openSession();

            BigDecimal codimp   = (BigDecimal) ctx.getLinhas()[0].getCampo("CODIMP");
            String importado    = (String)      ctx.getLinhas()[0].getCampo("IMPORTADOR");

            if ("S".equalsIgnoreCase(importado)) {
                ctx.mostraErro("Os itens já foram importados para a tabela de preço. Importação não permitida.");
                return;
            }

            JapeWrapper itensDao = JapeFactory.dao("AD_ITENSIMP");

            /* =====================================================================
             * Busca os produtos que tiveram alteração em GRUPOPIS, GRUPOCOFINS,
             * MVAPADRAO ou CODIPI, comparando com os valores da última importação.
             * Traz também os valores de imposto já calculados nessa última importação
             * (VLRICMS, VLRIPI, VLRST, ALIQST, ALIQPISCOFINS) para reutilizar no
             * cálculo do novo custo, sem precisar criar nota temporária.
             * ===================================================================== */
            sql = new NativeSql(jdbc);
            sql.appendSql(
                "SELECT " +
                "    PRO.CODPROD, " +
                "    PRO.GRUPOPIS, " +
                "    PRO.GRUPOCOFINS, " +
                "    PRO.MVAPADRAO, " +
                "    PRO.CODIPI, " +
                "    PRO.GRUPOICMS, " +
                "    ISNULL(IPI.PERCENTUAL, 0) AS ALIQIPI, " +  // alíquota IPI via TGFIPI
                "    ITE.CUSTO, " +
                "    ITE.VLRICMS, " +        // ICMS da última importação
                "    ITE.ALIQICMS, " +       // Alíquota ICMS da última importação
                "    ITE.VLRST, " +          // ST da última importação
                "    ITE.ALIQST " +          // Alíquota ST da última importação
                "FROM AD_IMPCUSTO IMP " +
                "INNER JOIN AD_ITENSIMP ITE ON ITE.CODIMP = IMP.CODIMP " +
                "INNER JOIN TGFPRO PRO       ON PRO.CODPROD = ITE.CODPROD " +
                "LEFT  JOIN TGFIPI IPI       ON IPI.CODIPI  = PRO.CODIPI " +  // join para pegar alíquota IPI
                "WHERE IMP.DHINC = ( " +
                "    SELECT MAX(I2.DHINC) " +
                "    FROM AD_IMPCUSTO I2 " +
                "    INNER JOIN AD_ITENSIMP T2 ON T2.CODIMP = I2.CODIMP " +
                "    WHERE T2.CODPROD = ITE.CODPROD " +
                ") " +
                "AND ( " +
                "    PRO.GRUPOPIS    <> ITE.GRUPOPIS    OR " +
                "    PRO.GRUPOCOFINS <> ITE.GRUPOCOFINS OR " +
                "    PRO.MVAPADRAO   <> ITE.PERCMVA     OR " +
                "    PRO.CODIPI      <> ITE.CODIPI " +
                ")"
            );

            rset = sql.executeQuery();

            int contador = 0;

            while (rset.next()) {

                BigDecimal codProd   = rset.getBigDecimal("CODPROD");
                BigDecimal vlrUnit   = nvl(rset.getBigDecimal("CUSTO"));
                BigDecimal vlrICMS   = nvl(rset.getBigDecimal("VLRICMS"));   // da última importação
                BigDecimal aliqICMS  = nvl(rset.getBigDecimal("ALIQICMS")); // da última importação
                BigDecimal vlrST     = nvl(rset.getBigDecimal("VLRST"));     // da última importação
                BigDecimal aliqST    = nvl(rset.getBigDecimal("ALIQST"));    // da última importação
                BigDecimal codtrib   = nvl(rset.getBigDecimal("GRUPOICMS"));
                String grupoPis      = rset.getString("GRUPOPIS");            // do produto (novo)
                String grupoCofins   = rset.getString("GRUPOCOFINS");         // do produto (novo)
                BigDecimal percMVA   = nvl(rset.getBigDecimal("MVAPADRAO")); // do produto (novo)
                BigDecimal codipi    = nvl(rset.getBigDecimal("CODIPI"));    // do produto (novo)
                BigDecimal aliqIPI   = nvl(rset.getBigDecimal("ALIQIPI"));   // do produto (novo)

                // IPI calculado com a alíquota atual do produto sobre o custo
                BigDecimal vlrIPI = vlrUnit.multiply(aliqIPI.divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP))
                        .setScale(2, RoundingMode.HALF_UP);

                // PIS/COFINS recalculado com o novo grupo do produto
                BigDecimal aliqPisCofins = BigDecimal.ZERO;
                if (grupoPis != null && "TODOS".equalsIgnoreCase(grupoPis.trim())) {
                    aliqPisCofins = new BigDecimal("0.0925");
                }

                BigDecimal vlrPisCofins = vlrUnit.subtract(vlrICMS)
                        .multiply(aliqPisCofins)
                        .setScale(2, RoundingMode.HALF_UP);

                /* =============================================================
                 * Custo dentro do estado:
                 *   vlrUnit + IPI + ST - PIS/COFINS - ICMS (se não houver ST)
                 * Custo fora do estado:
                 *   vlrUnit + IPI + ST - ICMS - PIS/COFINS
                 * Se CODTRIB = 60 (ST já recolhida): aplica redução de 18% no custoFora
                 * ============================================================= */
                BigDecimal custoDentro = vlrUnit
                        .add(vlrIPI)
                        .add(vlrST)
                        .subtract(vlrPisCofins)
                        .subtract(vlrST.compareTo(BigDecimal.ZERO) > 0 ? BigDecimal.ZERO : vlrICMS);

                BigDecimal custoFora = vlrUnit
                        .add(vlrIPI)
                        .add(vlrST)
                        .subtract(vlrICMS)
                        .subtract(vlrPisCofins);

                if (codtrib.compareTo(BigDecimal.valueOf(60)) == 0) {
                    BigDecimal desconto = custoFora.multiply(new BigDecimal("0.18"));
                    custoFora = custoFora.subtract(desconto);
                }

                /* =============================================================
                 * Verifica se o produto já existe no cadastro
                 * ============================================================= */
                DynamicVO voProd = JapeFactory.dao("Produto").findOne("CODPROD = ?", codProd);
                if (voProd == null) {
                    ctx.mostraErro("Produto " + codProd + " não encontrado no cadastro.");
                    continue;
                }

                /* =============================================================
                 * Insere o item na tabela de apoio com o custo e os valores
                 * de imposto já calculados, prontos para importação.
                 * ============================================================= */
                itensDao.create()
                        .set("CODIMP",        codimp)
                        .set("CODPROD",       codProd)
                        .set("CUSTO",         vlrUnit)
                        .set("CUSTABDENT",    custoDentro.setScale(2, RoundingMode.HALF_UP))
                        .set("CUSTABFORA",    custoFora.setScale(2, RoundingMode.HALF_UP))
                        .set("ALIQICMS",      aliqICMS)
                        .set("VLRICMS",       vlrICMS)
                        .set("VLRIPI",        vlrIPI)
                        .set("ALIQIPI",       aliqIPI)
                        .set("VLRST",         vlrST)
                        .set("ALIQST",        aliqST)
                        .set("PERCMVA",       percMVA)
                        .set("ALIQPISCOFINS", aliqPisCofins.multiply(BigDecimal.valueOf(100))) // grava em %
                        .set("VLRPISCOFINS",  vlrPisCofins)
                        .set("GRUPOPIS",      grupoPis)
                        .set("GRUPOCOFINS",   grupoCofins)
                        .set("CODIPI",        codipi)
                        .save();

                contador++;
            }

            if (contador == 0) {
                ctx.mostraErro("Nenhum produto com alteração de impostos encontrado.");
                return;
            }

            ctx.setMensagemRetorno("Itens atualizados com sucesso. Total inserido: " + contador);

        } catch (Exception e) {
            MGEModelException.throwMe(e);
        } finally {
            JdbcUtils.closeResultSet(rset);
            NativeSql.releaseResources(sql);
            JdbcWrapper.closeSession(jdbc);
            JapeSession.close(hnd);
        }
    }

    private BigDecimal nvl(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}