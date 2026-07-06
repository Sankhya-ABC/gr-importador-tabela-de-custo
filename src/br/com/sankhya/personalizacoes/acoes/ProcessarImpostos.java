package br.com.sankhya.personalizacoes.acoes;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

import org.springframework.jdbc.support.JdbcUtils;

import com.sankhya.util.TimeUtils;

import br.com.sankhya.extensions.actionbutton.AcaoRotinaJava;
import br.com.sankhya.extensions.actionbutton.ContextoAcao;
import br.com.sankhya.jape.EntityFacade;
import br.com.sankhya.jape.core.JapeSession;
import br.com.sankhya.jape.core.JapeSession.SessionHandle;
import br.com.sankhya.jape.dao.JdbcWrapper;
import br.com.sankhya.jape.sql.NativeSql;
import br.com.sankhya.jape.util.JapeSessionContext;
import br.com.sankhya.jape.vo.DynamicVO;
import br.com.sankhya.jape.wrapper.JapeFactory;
import br.com.sankhya.jape.wrapper.JapeWrapper;
import br.com.sankhya.modelcore.MGEModelException;
import br.com.sankhya.modelcore.comercial.CentralFinanceiro;
import br.com.sankhya.modelcore.comercial.impostos.ImpostosHelpper;
import br.com.sankhya.modelcore.util.DynamicEntityNames;
import br.com.sankhya.modelcore.util.EntityFacadeFactory;

public class ProcessarImpostos implements AcaoRotinaJava {

    @Override
    public void doAction(ContextoAcao ctx) throws Exception {

        JdbcWrapper jdbc = null;
        NativeSql sql = null;
        ResultSet rset = null;
        SessionHandle hnd = null;
        BigDecimal nunota = null;

        BigDecimal codimp = (BigDecimal) ctx.getLinhas()[0].getCampo("CODIMP");
        BigDecimal codparc = (BigDecimal) ctx.getLinhas()[0].getCampo("CODPARC");
        String importado  = (String) ctx.getLinhas()[0].getCampo("IMPORTADOR");
        
        try {
            hnd = JapeSession.open();
            hnd.setFindersMaxRows(-1);

            EntityFacade dwf = EntityFacadeFactory.getDWFFacade();
            jdbc = dwf.getJdbcWrapper();
            jdbc.openSession();

            sql = new NativeSql(jdbc);


            if ("S".equalsIgnoreCase(importado)) {
                ctx.mostraErro("Os itens já foram importados para a tabela de preço. Importação não permitida.");
                return;
            }
            
            JapeSessionContext.putProperty("br.com.sankhya.com.CentralCompraVenda", true);
            
			JapeWrapper cabecalhoDao = JapeFactory.dao(DynamicEntityNames.CABECALHO_NOTA);

		    DynamicVO cabecalhoVO = cabecalhoDao.create()
			.set("NUMNOTA", BigDecimal.ZERO)
		    .set("CODEMP", BigDecimal.ONE)
		    .set("CODPARC", codparc)
		    .set("CODTIPOPER", BigDecimal.valueOf(8400))
		    .set("TIPMOV", "O")
		    .set("CODTIPVENDA", BigDecimal.valueOf(11))
		    .set("DTNEG", TimeUtils.getNow())
		    .set("DTALTER", TimeUtils.getNow())
		    .set("DTENTSAI", TimeUtils.getNow())
		    .set("DTMOV", TimeUtils.getNow())
		    .set("PENDENTE",  "S")
			.set("CODUSU", BigDecimal.ZERO)
			.set("CODNAT", BigDecimal.valueOf(3070100))
			.set("CODCENCUS", BigDecimal.valueOf(102001))
			.set("ISSRETIDO", "N")
			.set("TPRETISS", "1")
			.set("NUFOP", BigDecimal.valueOf(2))
			.save();

		    nunota = cabecalhoVO.asBigDecimal("NUNOTA");

            JapeWrapper itensDAO = JapeFactory.dao("AD_ITENSIMP");
            Collection<DynamicVO> itensImportados = itensDAO.find("CODIMP = ?", codimp);

            Map<BigDecimal, DynamicVO> mapItensImportados = new HashMap<>();
            for (DynamicVO vo : itensImportados) {
                mapItensImportados.put(vo.asBigDecimal("CODPROD"), vo);
            }

            JapeWrapper itensNotaDAO = JapeFactory.dao(DynamicEntityNames.ITEM_NOTA);
            JapeWrapper produtoDAO = JapeFactory.dao(DynamicEntityNames.PRODUTO);

            for (DynamicVO impVO : itensImportados) {

                BigDecimal codprod = impVO.asBigDecimal("CODPROD");
                BigDecimal custo = impVO.asBigDecimal("CUSTO");

                DynamicVO produtoVO = produtoDAO.findByPK(codprod);

                DynamicVO novoItem = itensNotaDAO.create()
                        .set("NUNOTA", nunota)
                        .set("CODVOL", produtoVO.asString("CODVOL"))
                        .set("CODPROD", codprod)
                        .set("VLRUNIT", custo)
                        .set("QTDNEG", BigDecimal.ONE)
                        .set("VLRTOT", custo)
                        .set("QTDENTREGUE", BigDecimal.ZERO)
                        .set("PENDENTE", "S")
                        .set("ATUALESTOQUE", BigDecimal.ZERO)
                        .set("CODLOCALORIG", BigDecimal.valueOf(10100))
                        .set("CODIPI", produtoVO.asBigDecimal("CODIPI"))
                        .set("CODTRIB", produtoVO.asBigDecimal("GRUPOICMS"))
                        .save();

                BigDecimal sequencia = novoItem.asBigDecimal("SEQUENCIA");

                itensDAO.prepareToUpdate(impVO)
                        .set("SEQUENCIA_NOTA", sequencia)
                        .update();
            }

            ImpostosHelpper impHelper = new ImpostosHelpper();
            impHelper.setForcarRecalculo(true);
            impHelper.setForcarRecalculoIpiZero(true);
            impHelper.calcularImpostos(nunota);
            impHelper.recalculaICMSCab();
            impHelper.calculaICMS(true);

            CentralFinanceiro cf = new CentralFinanceiro();
            cf.inicializaNota(nunota);
            cf.refazerFinanceiro();
            
            Collection<DynamicVO> itensNota = itensNotaDAO.find("NUNOTA = ?", nunota);

            for (DynamicVO itensNotaVO : itensNota) {

                BigDecimal sequencia = itensNotaVO.asBigDecimal("SEQUENCIA");
                
			    JapeWrapper impostoDao = JapeFactory.dao("ImpostoItemNota");
			    DynamicVO impostoVO = impostoDao.findOne("NUNOTA = ? AND SEQUENCIA = ? AND CODIMP = 2", 
			    		itensNotaVO.asBigDecimal("NUNOTA"), itensNotaVO.asBigDecimal("SEQUENCIA"));

			    JapeWrapper produtoDao = JapeFactory.dao(DynamicEntityNames.PRODUTO);
			    DynamicVO produtoVO = produtoDao.findByPK(itensNotaVO.asBigDecimal("CODPROD"));
                
			    BigDecimal aliqST = BigDecimal.ZERO;
			    BigDecimal percMVA = BigDecimal.ZERO;
			    BigDecimal codipi = BigDecimal.ZERO;

			    if (impostoVO != null) {
			        aliqST  = impostoVO.asBigDecimal("ALIQUOTA");
			    }
			    
		        percMVA = produtoVO.asBigDecimal("MVAPADRAO");
		        codipi =  produtoVO.asBigDecimal("CODIPI");

			    BigDecimal vlrUnit = itensNotaVO.asBigDecimal("VLRUNIT");
			    BigDecimal vlrICMS = itensNotaVO.asBigDecimal("VLRICMS");
			    BigDecimal vlrIPI  = itensNotaVO.asBigDecimal("VLRIPI");
			    BigDecimal vlrST   = itensNotaVO.asBigDecimal("VLRSUBST");
			    BigDecimal codtrib   = itensNotaVO.asBigDecimal("CODTRIB");

			    BigDecimal aliqPisCofins = BigDecimal.ZERO;
			    String grupoPis = produtoVO.asString("GRUPOPIS");
			    String grupoCofins = produtoVO.asString("GRUPOCOFINS");

			    if ("TODOS".equalsIgnoreCase(grupoPis)) {
			        aliqPisCofins = new BigDecimal("0.0925");
			    }

			    BigDecimal vlrPisCofins = (vlrUnit.subtract(vlrICMS))
                        .multiply(aliqPisCofins);
			    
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

			    if (codtrib != null && codtrib.compareTo(BigDecimal.valueOf(60)) == 0) {
			        BigDecimal desconto = custoFora.multiply(new BigDecimal("0.18"));
			        custoFora = custoFora.subtract(desconto);
			    }

			    NativeSql queryCab = new NativeSql(jdbc);
			    queryCab.appendSql(
			            "UPDATE AD_ITENSIMP SET " +
			            "    CODPROD     = :CODPROD, " +
			            "    CUSTO       = :CUSTO, " +
			            "    CUSTABDENT  = :CUSTABDENT, " +
			            "    CUSTABFORA  = :CUSTABFORA, " +
			            "    ALIQICMS    = :ALIQICMS, " +
			            "    VLRICMS     = :VLRICMS, " +
			            "    ALIQST      = :ALIQST, " +
			            "    VLRST       = :VLRST, " +
			            "    ALIQIPI     = :ALIQIPI, " +
			            "    VLRIPI      = :VLRIPI, " +
			            "    PERCMVA     = :PERCMVA, " +
			            "    ALIQPISCOFINS = :ALIQPISCOFINS, " +
			            "    VLRPISCOFINS = :VLRPISCOFINS, " +
			            "    GRUPOPIS = :GRUPOPIS, " +
			            "    GRUPOCOFINS = :GRUPOCOFINS, " +
			            "    CODIPI = :CODIPI " +
			            "WHERE SEQUENCIA_NOTA = :SEQUENCIA_NOTA " +
			            "AND CODIMP = :CODIMP"

			    );

			    queryCab.setNamedParameter("CODPROD", itensNotaVO.asBigDecimal("CODPROD"));
			    queryCab.setNamedParameter("CUSTO", vlrUnit);
			    queryCab.setNamedParameter("CUSTABDENT", custoDentro.setScale(2, RoundingMode.HALF_UP));
			    queryCab.setNamedParameter("CUSTABFORA", custoFora.setScale(2, RoundingMode.HALF_UP));
			    queryCab.setNamedParameter("ALIQICMS", itensNotaVO.asBigDecimal("ALIQICMS"));
			    queryCab.setNamedParameter("VLRICMS", vlrICMS);
			    queryCab.setNamedParameter("ALIQST", aliqST);
			    queryCab.setNamedParameter("VLRST", vlrST);
			    queryCab.setNamedParameter("ALIQIPI", itensNotaVO.asBigDecimal("ALIQIPI"));
			    queryCab.setNamedParameter("VLRIPI", vlrIPI);
			    queryCab.setNamedParameter("PERCMVA", percMVA);
			    queryCab.setNamedParameter("ALIQPISCOFINS", aliqPisCofins.multiply(BigDecimal.valueOf(100)));
			    queryCab.setNamedParameter("VLRPISCOFINS", vlrPisCofins);
			    queryCab.setNamedParameter("GRUPOPIS", grupoPis);
			    queryCab.setNamedParameter("GRUPOCOFINS", grupoCofins);
			    queryCab.setNamedParameter("CODIPI", codipi);
			    queryCab.setNamedParameter("SEQUENCIA_NOTA", sequencia);
			    queryCab.setNamedParameter("CODIMP", codimp);

			    queryCab.executeUpdate();
            }

            itensNotaDAO.deleteByCriteria("NUNOTA = ?", nunota);
            cabecalhoDao.deleteByCriteria("NUNOTA = ?", nunota);

            ctx.setMensagemRetorno("Processamento concluído com sucesso!");

        } catch (Exception e) {
            MGEModelException.throwMe(e);
        } finally {
            JdbcUtils.closeResultSet(rset);
            NativeSql.releaseResources(sql);
            JdbcWrapper.closeSession(jdbc);
            JapeSession.close(hnd);
        }
    }
}

