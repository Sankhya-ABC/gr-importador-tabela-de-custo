package br.com.sankhya.personalizacoes.acoes;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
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
import br.com.sankhya.modelcore.util.DynamicEntityNames;
import br.com.sankhya.modelcore.util.EntityFacadeFactory;

public class ImportarPlanilha implements AcaoRotinaJava {

	@Override
	public void doAction(ContextoAcao ctx) throws Exception {

		JdbcWrapper jdbc = null;
		NativeSql sql = null;
		ResultSet rset = null;
		SessionHandle hnd = null;
		BigDecimal codimp = null;

		byte[] arquivo = null;

		codimp = (BigDecimal) ctx.getLinhas()[0].getCampo("CODIMP");
        String importado  = (String) ctx.getLinhas()[0].getCampo("IMPORTADOR");

		try {
			hnd = JapeSession.open();
			hnd.setFindersMaxRows(-1);
			EntityFacade entity = EntityFacadeFactory.getDWFFacade();
			jdbc = entity.getJdbcWrapper();
			jdbc.openSession();

			sql = new NativeSql(jdbc);
		
			EntityFacade dwf = EntityFacadeFactory.getDWFFacade();
			jdbc = dwf.getJdbcWrapper();
			jdbc.openSession();		
			
            if ("S".equalsIgnoreCase(importado)) {
                ctx.mostraErro("Os itens já foram importados para a tabela de preço. Importação não permitida.");
                return;
            }
			
			JapeWrapper itensDao = JapeFactory.dao("AD_ITENSIMP");

			boolean jaImportado = !itensDao.find("CODIMP = ?", codimp).isEmpty();

	           if (jaImportado) {
	               boolean confirmar = ctx.confirmarSimNao(
	                   "Importação já existente",
	                   "Esta importação já foi processada anteriormente.\nDeseja importar novamente e sobrescrever os dados?",
	                   1
	               );
	               if (!confirmar) {
	                   ctx.mostraErro("Operação cancelada pelo usuário.");
	                   return;
	               }
	           }

	        itensDao.deleteByCriteria("CODIMP = ?", codimp);
					    
			arquivo = obterArquivoImportador(jdbc, codimp);

			Iterator<Row> planilha = getPlanilha(arquivo);

			List<Map<String, Object>> dadosList = new ArrayList<>();

			Row headerRow = planilha.next();
			Map<String, Integer> headerMap = new HashMap<>();
			headerRow.forEach(cell -> headerMap.put(cell.getStringCellValue().trim(), cell.getColumnIndex()));

			List<String> erros = new ArrayList<>();

			while (planilha.hasNext()) {
			    Row row = planilha.next();
			    Map<String, Object> linhaDados = new HashMap<>();

			    if (isRowEmpty(row)) {
			        continue;
			    }

			    int numeroLinha = row.getRowNum() + 1;

			    processaBigDecimal(row, headerMap, "Produtos", linhaDados, erros, numeroLinha);
			    processaBigDecimal(row, headerMap, "Custo", linhaDados, erros, numeroLinha);

			    if (erros.isEmpty()) {
			        dadosList.add(linhaDados);
			    }
			}

			if (!erros.isEmpty()) {
				for (String erro : erros) {
					ctx.mostraErro(erro);
				}
			}
		    
			
			for (Map<String, Object> dados : dadosList) {

			    BigDecimal produto = (BigDecimal) dados.get("PRODUTOS");
			    BigDecimal custo   = (BigDecimal) dados.get("CUSTO");

			    DynamicVO voProd = JapeFactory.dao(DynamicEntityNames.PRODUTO)
			            .findOne("CODPROD = ?", produto);

			    if (voProd == null) {
			        ctx.mostraErro("Erro: O código de produto " + produto + " não existe na tabela de produtos.");
			    }

			    itensDao.create()
			        .set("CODIMP", codimp)
			        .set("CODPROD", produto)
			        .set("CUSTO", custo)
			        .save();
			}
			
			ctx.setMensagemRetorno("Planilha importada com sucesso");

		} catch (Exception e) {
			MGEModelException.throwMe(e);
		} finally {
			JdbcUtils.closeResultSet(rset);
			NativeSql.releaseResources(sql);
			JdbcWrapper.closeSession(jdbc);
			JapeSession.close(hnd);
		}
	}

	private byte[] getBytesFile(ResultSet rs, String colName) throws Exception {
		int length;
		InputStream in = rs.getBinaryStream(colName);
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		StringBuffer buf = new StringBuffer();
		byte[] b = new byte[2048];
		boolean hasFileInfo = false;
		boolean writeDirectly = false;
		int offset = 0;
		while ((length = in.read(b)) > 0) {
			if (writeDirectly) {
				baos.write(b, 0, length);
				continue;
			}
			offset = buf.length();
			buf.append(new String(b));
			if (!hasFileInfo && "__start_fileinformation__".equals(buf.substring(0, 25))) {
				hasFileInfo = true;
			}
			if (hasFileInfo) {
				int i = buf.indexOf("__end_fileinformation__");
				if (i <= -1)
					continue;
				i += 23;
				baos.write(b, i, length - (i -= offset));
				writeDirectly = true;
				continue;
			}
			baos.write(b, 0, length);
			writeDirectly = true;
		}
		baos.flush();
		in.close();
		return baos.toByteArray();
	}

	public Iterator<Row> getPlanilha(byte[] file) throws Exception {
		Iterator<Row> rowIterator = null;
		try {
			ByteArrayInputStream is = new ByteArrayInputStream(file);

			Workbook myWorkBook = WorkbookFactory.create(is);

			Sheet mySheet = myWorkBook.getSheetAt(0);

			rowIterator = mySheet.iterator();
		} catch (IOException | InvalidFormatException e) {
			e.printStackTrace();
		}

		return rowIterator;
	}

	private byte[] obterArquivoImportador(JdbcWrapper jdbc, BigDecimal codimport) throws SQLException {
		NativeSql sql = new NativeSql(jdbc);
		sql.appendSql("SELECT ARQUIVO FROM SANKHYA.AD_IMPCUSTO WHERE CODIMP = :CODIMPORT");
		sql.setNamedParameter("CODIMPORT", codimport);

		ResultSet rset = null;
		try {
			rset = sql.executeQuery();
		} catch (Exception e) {
			e.printStackTrace();
		}
		if (rset.next()) {
			try {
				return getBytesFile(rset, "ARQUIVO");
			} catch (Exception e) {
				e.printStackTrace();
			}
		}
		return null;
	}


	private boolean isRowEmpty(Row row) {
		if (row == null) {
			return true;
		}

		for (int cellNum = 0; cellNum < row.getLastCellNum(); cellNum++) {
			Cell cell = row.getCell(cellNum);
			if (cell != null && cell.getCellType() != Cell.CELL_TYPE_BLANK) {
				if (cell.getCellType() == Cell.CELL_TYPE_STRING && !cell.getStringCellValue().trim().isEmpty()) {
					return false;
				}
				if (cell.getCellType() == Cell.CELL_TYPE_NUMERIC) {
					return false;
				}
			}
		}
		return true;
	}
	
	private void processaBigDecimal(Row row, Map<String, Integer> headerMap, String colName, Map<String, Object> linhaDados,List<String> erros, int numeroLinha) {

	    Integer colIndex = headerMap.get(colName);
	    if (colIndex == null) {
	        erros.add("Erro: O cabeçalho '" + colName + "' não foi encontrado na planilha.");
	        return;
	    }

	    Cell cell = row.getCell(colIndex);
	    if (cell == null || cell.getCellType() == Cell.CELL_TYPE_BLANK) {
	        erros.add("Erro na linha " + numeroLinha + ": O campo '" + colName + "' não pode estar em branco.");
	        return;
	    }

	    try {
	        BigDecimal valor = null;

	        switch (cell.getCellType()) {
	            case Cell.CELL_TYPE_NUMERIC:
	                valor = BigDecimal.valueOf(cell.getNumericCellValue());
	                break;

	            case Cell.CELL_TYPE_STRING:
	                String texto = cell.getStringCellValue().trim().replace(",", ".");
	                if (!texto.matches("\\d+(\\.\\d+)?")) {
	                    erros.add("Erro na linha " + numeroLinha + ": Valor inválido para '" + colName + "'.");
	                    return;
	                }
	                valor = new BigDecimal(texto);
	                break;

	            default:
	                erros.add("Erro na linha " + numeroLinha + ": Tipo de dado inválido para '" + colName + "'.");
	                return;
	        }

	        linhaDados.put(colName.toUpperCase().replace(" ", ""), valor);

	    } catch (Exception e) {
	        erros.add("Erro na linha " + numeroLinha + " (" + colName + "): " + e.getMessage());
	    }
	}
}
