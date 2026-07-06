package br.com.sankhya.personalizacoes.acoes;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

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

public class enviarItens implements AcaoRotinaJava {
	
	public void doAction(ContextoAcao ctx) throws Exception {
		
		JdbcWrapper jdbc = null;
		NativeSql sql = null;
		ResultSet rset = null;
		SessionHandle hnd = null;
				
		Timestamp dtvigor = (Timestamp) ctx.getLinhas()[0].getCampo("DTVIGOR");
		Timestamp dhalter = (Timestamp) ctx.getLinhas()[0].getCampo("DHALTER");
		BigDecimal codimp = (BigDecimal) ctx.getLinhas()[0].getCampo("CODIMP");

		// 4 tabelas de preço
		BigDecimal codtabZero = (BigDecimal) ctx.getLinhas()[0].getCampo("CODTABZERO");
		BigDecimal codtabUm   = (BigDecimal) ctx.getLinhas()[0].getCampo("CODTABUM");
		BigDecimal codtabDois = (BigDecimal) ctx.getLinhas()[0].getCampo("CODTABDOIS");
		BigDecimal codtabTres = (BigDecimal) ctx.getLinhas()[0].getCampo("CODTABTRES");
        String importado  = (String) ctx.getLinhas()[0].getCampo("IMPORTADOR");

		List<BigDecimal> tabelas = Arrays.asList(codtabZero, codtabUm, codtabDois, codtabTres);

		try {
			hnd = JapeSession.open();
			hnd.setFindersMaxRows(-1);
			EntityFacade entity = EntityFacadeFactory.getDWFFacade();
			jdbc = entity.getJdbcWrapper();
			jdbc.openSession();

			sql = new NativeSql(jdbc);
			

            if ("S".equalsIgnoreCase(importado)) {
                ctx.mostraErro("Os itens já foram importados para a tabela de preço. Importação não permitida.");
                return;
            }
			
		    JapeWrapper tabPrecoDao = JapeFactory.dao("TabelaPreco");        
		    JapeWrapper itemTabPrecoDao = JapeFactory.dao("Excecao");     
		    JapeWrapper importadorDAO = JapeFactory.dao("AD_IMPCUSTO");           
		    JapeWrapper itensDAO = JapeFactory.dao("AD_ITENSIMP");           
		    JapeWrapper produtoDAO = JapeFactory.dao("Produto");

		    // Coleta todos os itens importados
		    Collection<DynamicVO> dynamicVOs = itensDAO.find("CODIMP = ?", codimp);

		    for (BigDecimal codtab : tabelas) {
		    	if (codtab == null)
		    		continue; // ignora campos nulos

			    DynamicVO tabelaVO = tabPrecoDao.findOne("CODTAB = ? AND DTVIGOR = ?", codtab, dtvigor);
			    BigDecimal nutab;

			    if (tabelaVO == null) {
			        tabelaVO = tabPrecoDao.create()
			            .set("DTVIGOR", dtvigor)
			            .set("CODTAB", codtab)
			            .set("CODTABORIG", codtab)
			            .set("DTALTER", dhalter)
			            .save();

			        nutab = tabelaVO.asBigDecimal("NUTAB");
			    } else {
			        nutab = tabelaVO.asBigDecimal("NUTAB");
			    }

	            for (DynamicVO itensVO : dynamicVOs) {

	            	BigDecimal vlrVenda = BigDecimal.ZERO;

	            	if (codtab.equals(codtabZero)) {
	            		DynamicVO produtoVO = produtoDAO.findByPK(itensVO.asBigDecimal("CODPROD"));
	            		
	            		BigDecimal custoBDent = itensVO.asBigDecimal("CUSTABDENT");
	            		
	            		BigDecimal margLucro = produtoVO.asBigDecimal("MARGLUCRO") != null 
	            				? produtoVO.asBigDecimal("MARGLUCRO") 
	            				: BigDecimal.ZERO;
	            		
                        String tipsubst = produtoVO.asString("TIPSUBST");
                        BigDecimal icms = "A".equals(tipsubst)
                                ? BigDecimal.ZERO
                                : new BigDecimal("0.18");
                        
                        String grupopis = produtoVO.asString("GRUPOPIS");
                        BigDecimal pisCofins = "TODOS".equals(grupopis)
                                ? new BigDecimal("0.0925")
                                : BigDecimal.ZERO;
                        
                        BigDecimal divisor = BigDecimal.ONE
                                .subtract(icms.add(BigDecimal.ONE.subtract(icms).multiply(pisCofins)))
                                .subtract(margLucro.divide(new BigDecimal("100"), 10, BigDecimal.ROUND_HALF_UP));

                        if (divisor.compareTo(BigDecimal.ZERO) != 0) {
                            vlrVenda = custoBDent.divide(divisor, 10, BigDecimal.ROUND_HALF_UP);
                        }

	            	} else if (codtab.equals(codtabUm)) {
	            		// Tabela 1 → CUSTO
	            		vlrVenda = itensVO.asBigDecimal("CUSTO");

	            	} else if (codtab.equals(codtabDois)) {
	            		// Tabela 2 → CUSTABDENT
	            		vlrVenda = itensVO.asBigDecimal("CUSTABDENT");

	            	} else if (codtab.equals(codtabTres)) {
	            		// Tabela 3 → CUSTABFORA
	            		vlrVenda = itensVO.asBigDecimal("CUSTABFORA");
	            	}

	                DynamicVO itensTab = itemTabPrecoDao.findOne(
	                        "NUTAB = ? AND CODPROD = ? AND CODLOCAL = ? AND CONTROLE = ?",
	                        nutab,
	                        itensVO.asBigDecimal("CODPROD"),
	                        BigDecimal.ZERO,
	                        "");

	                if (itensTab == null) {
	                    itemTabPrecoDao.create()
	                            .set("NUTAB", nutab)
	                            .set("CODPROD", itensVO.asBigDecimal("CODPROD"))
	                            .set("CODLOCAL", BigDecimal.ZERO)
	                            .set("CONTROLE", "")
	                            .set("VLRVENDA", vlrVenda)
	                            .set("DHALTREG", new Timestamp(System.currentTimeMillis()))
	                            .set("CODUSUALTREG", ctx.getUsuarioLogado())
	                            .save();
	                } else {
	                    itemTabPrecoDao.prepareToUpdate(itensTab)
	                            .set("VLRVENDA", vlrVenda)
	                            .set("DHALTREG", new Timestamp(System.currentTimeMillis()))
	                            .set("CODUSUALTREG", ctx.getUsuarioLogado())
	                            .update();
	                }
	            }

		    }

		    DynamicVO impVO = importadorDAO.findByPK(codimp);

		    importadorDAO.prepareToUpdate(impVO)
		            .set("IMPORTADOR", "S")
		            .update();
		    
		    ctx.setMensagemRetorno("Tabelas de preço atualizadas com sucesso!!!");
				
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
