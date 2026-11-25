package br.ufes.sigpesq.dao;

import br.ufes.sigpesq.config.DatabaseConnection;
import br.ufes.sigpesq.model.AlocacaoFinanciamento;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

public class AlocacaoFinanciamentoDAO {

    public List<AlocacaoFinanciamento> listar() {
        String sql = "SELECT al.id_alocacao, al.codigo_projeto, p.titulo, al.id_financiamento, "
                   + "ag.sigla, f.tipo_fomento, al.modalidade, al.valor_destinado "
                   + "FROM alocacao_financiamento al "
                   + "JOIN projeto_pesquisa p ON p.codigo = al.codigo_projeto "
                   + "JOIN financiamento f ON f.id_financiamento = al.id_financiamento "
                   + "JOIN agencia_fomento ag ON ag.id_agencia = f.id_agencia "
                   + "ORDER BY ag.sigla, al.codigo_projeto";
        List<AlocacaoFinanciamento> lista = new ArrayList<>();
        try (Connection con = DatabaseConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                AlocacaoFinanciamento a = new AlocacaoFinanciamento();
                a.setIdAlocacao(rs.getInt("id_alocacao"));
                a.setCodigoProjeto(rs.getString("codigo_projeto"));
                a.setTituloProjeto(rs.getString("titulo"));
                a.setIdFinanciamento(rs.getInt("id_financiamento"));
                a.setSiglaAgencia(rs.getString("sigla"));
                a.setTipoFomento(rs.getString("tipo_fomento"));
                a.setModalidade(rs.getString("modalidade"));
                a.setValorDestinado(rs.getBigDecimal("valor_destinado"));
                lista.add(a);
            }
        } catch (SQLException e) {
            throw new RuntimeException("Erro ao listar alocações", e);
        }
        return lista;
    }

    /** Destina parte de um financiamento a um projeto (RF-08 / RF-22). O limite (RN-16) e checado por trigger. */
    public void inserir(AlocacaoFinanciamento a) {
        String sqlFin = "SELECT f.valor_total, "
                      + "COUNT(al.id_alocacao) AS qtd_alocacoes, "
                      + "COALESCE(SUM(CASE WHEN al.modalidade = 'Total' THEN 1 ELSE 0 END), 0) AS qtd_total "
                      + "FROM financiamento f "
                      + "LEFT JOIN alocacao_financiamento al ON al.id_financiamento = f.id_financiamento "
                      + "WHERE f.id_financiamento = ? AND f.ativo = TRUE "
                      + "GROUP BY f.id_financiamento, f.valor_total";
        String sql = "INSERT INTO alocacao_financiamento (codigo_projeto, id_financiamento, modalidade, valor_destinado) "
                   + "VALUES (?, ?, ?, ?)";
        try (Connection con = DatabaseConnection.getConnection()) {
            try (PreparedStatement psFin = con.prepareStatement(sqlFin)) {
                psFin.setInt(1, a.getIdFinanciamento());
                try (ResultSet rs = psFin.executeQuery()) {
                    if (!rs.next()) {
                        throw new IllegalArgumentException("Financiamento não encontrado ou inativo.");
                    }
                    BigDecimal valorTotal = rs.getBigDecimal("valor_total");
                    int qtdAlocacoes = rs.getInt("qtd_alocacoes");
                    int qtdTotal = rs.getInt("qtd_total");

                    if (qtdTotal > 0) {
                        throw new IllegalArgumentException("RN-08: Este financiamento já foi alocado na modalidade Total para outro projeto.");
                    }
                    if ("Total".equals(a.getModalidade())) {
                        if (qtdAlocacoes > 0) {
                            throw new IllegalArgumentException("RN-08: Não é possível usar modalidade Total em um financiamento que já possui alocações parciais.");
                        }
                        if (a.getValorDestinado().compareTo(valorTotal) != 0) {
                            throw new IllegalArgumentException("RN-08: Na modalidade Total, o valor destinado deve corresponder a 100% do valor total (R$ " + valorTotal + ").");
                        }
                    }
                }
            }
            try (PreparedStatement ps = con.prepareStatement(sql, PreparedStatement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, a.getCodigoProjeto());
                ps.setInt(2, a.getIdFinanciamento());
                ps.setString(3, a.getModalidade());
                ps.setBigDecimal(4, a.getValorDestinado());
                ps.executeUpdate();
                try (ResultSet chave = ps.getGeneratedKeys()) {
                    if (chave.next()) a.setIdAlocacao(chave.getInt(1));
                }
            }
        } catch (SQLException e) {
            throw ErrosBanco.traduzir(e, "Esse financiamento já foi alocado para este projeto.");
        }
    }
}
