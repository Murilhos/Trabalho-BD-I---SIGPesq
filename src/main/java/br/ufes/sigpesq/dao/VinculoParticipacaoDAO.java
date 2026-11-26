package br.ufes.sigpesq.dao;

import br.ufes.sigpesq.config.DatabaseConnection;
import br.ufes.sigpesq.model.VinculoParticipacao;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

public class VinculoParticipacaoDAO {

    /**
     * Lista os vinculos (RF-06). Se codigoProjeto for informado, mostra so os
     * participantes daquele projeto (UC-09). Ignorando cadastros inativados (RF-24).
     */
    public List<VinculoParticipacao> listar(String codigoProjeto) {
        String sql = "SELECT v.id_vinculo, v.id_participante, v.codigo_projeto, v.funcao, "
                   + "v.data_entrada, v.data_saida, pt.nome, pt.tipo, p.titulo "
                   + "FROM vinculo_participacao v "
                   + "JOIN participante pt ON pt.id_participante = v.id_participante "
                   + "JOIN projeto_pesquisa p ON p.codigo = v.codigo_projeto "
                   + "WHERE pt.ativo = TRUE AND p.ativo = TRUE "
                   + (codigoProjeto != null ? "AND v.codigo_projeto = ? " : "")
                   + "ORDER BY v.codigo_projeto, v.data_entrada";
        List<VinculoParticipacao> lista = new ArrayList<>();
        try (Connection con = DatabaseConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql)) {
            if (codigoProjeto != null) ps.setString(1, codigoProjeto);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    VinculoParticipacao v = new VinculoParticipacao();
                    v.setIdVinculo(rs.getInt("id_vinculo"));
                    v.setIdParticipante(rs.getInt("id_participante"));
                    v.setCodigoProjeto(rs.getString("codigo_projeto"));
                    v.setFuncao(rs.getString("funcao"));
                    v.setDataEntrada(rs.getDate("data_entrada").toLocalDate());
                    Date saida = rs.getDate("data_saida");
                    v.setDataSaida(saida != null ? saida.toLocalDate() : null);
                    v.setNomeParticipante(rs.getString("nome"));
                    v.setTipoParticipante(rs.getString("tipo"));
                    v.setTituloProjeto(rs.getString("titulo"));
                    lista.add(v);
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Erro ao listar vínculos", e);
        }
        return lista;
    }

    /** Vincula um participante a um projeto (RF-04). RN-17, RN-19 e RN-01 sao checadas pelo banco. */
    public void inserir(VinculoParticipacao v) {
        String sqlAtivo = "SELECT ativo FROM participante WHERE id_participante = ?";
        String sql = "INSERT INTO vinculo_participacao "
                   + "(id_participante, codigo_projeto, funcao, data_entrada, data_saida) VALUES (?, ?, ?, ?, ?)";
        try (Connection con = DatabaseConnection.getConnection()) {
            try (PreparedStatement psCheck = con.prepareStatement(sqlAtivo)) {
                psCheck.setInt(1, v.getIdParticipante());
                try (ResultSet rs = psCheck.executeQuery()) {
                    if (rs.next() && !rs.getBoolean("ativo")) {
                        throw new IllegalArgumentException("RF-24: Não é possível vincular um participante inativo.");
                    }
                }
            }
            try (PreparedStatement ps = con.prepareStatement(sql, PreparedStatement.RETURN_GENERATED_KEYS)) {
                ps.setInt(1, v.getIdParticipante());
                ps.setString(2, v.getCodigoProjeto());
                ps.setString(3, v.getFuncao());
                ps.setDate(4, Date.valueOf(v.getDataEntrada()));
                ps.setDate(5, v.getDataSaida() != null ? Date.valueOf(v.getDataSaida()) : null);
                ps.executeUpdate();
                try (ResultSet chave = ps.getGeneratedKeys()) {
                    if (chave.next()) v.setIdVinculo(chave.getInt(1));
                }
            }
        } catch (SQLException e) {
            throw ErrosBanco.traduzir(e,
                "RN-19: esse participante já tem um vínculo ativo com a mesma função neste projeto.");
        }
    }

    /** Encerra um vinculo ativo registrando a data de saida (RF-17). */
    public void encerrar(int idVinculo, LocalDate dataSaida) {
        String sql = "UPDATE vinculo_participacao SET data_saida = ? WHERE id_vinculo = ? AND data_saida IS NULL";
        try (Connection con = DatabaseConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setDate(1, Date.valueOf(dataSaida));
            ps.setInt(2, idVinculo);
            if (ps.executeUpdate() == 0) {
                throw new IllegalArgumentException("Vínculo não encontrado ou já encerrado.");
            }
        } catch (SQLException e) {
            throw ErrosBanco.traduzir(e, "Erro ao encerrar vínculo.");
        }
    }

    /**
     * Lista todos os projetos (ativos e historico) ligados a um participante,
     * combinando vinculo_participacao e coordenacao direta em projeto_pesquisa.
     */
    public List<Map<String, Object>> listarProjetosDoParticipante(int idParticipante) {
        String sql =
            "SELECT p.codigo, p.titulo, p.situacao, v.funcao, v.data_entrada, v.data_saida "
          + "FROM vinculo_participacao v "
          + "JOIN projeto_pesquisa p ON p.codigo = v.codigo_projeto "
          + "WHERE v.id_participante = ? AND p.ativo = TRUE "
          + "UNION ALL "
          + "SELECT p.codigo, p.titulo, p.situacao, 'Coordenador' AS funcao, p.data_inicio AS data_entrada, "
          + "       CASE WHEN p.situacao = 'Em andamento' THEN NULL ELSE p.data_termino END AS data_saida "
          + "FROM projeto_pesquisa p "
          + "WHERE p.id_coordenador = ? AND p.ativo = TRUE "
          + "  AND NOT EXISTS ( "
          + "      SELECT 1 FROM vinculo_participacao v2 "
          + "      WHERE v2.codigo_projeto = p.codigo "
          + "        AND v2.id_participante = p.id_coordenador "
          + "        AND v2.funcao = 'Coordenador' "
          + "  ) "
          + "ORDER BY (data_saida IS NOT NULL), situacao, codigo";

        List<Map<String, Object>> lista = new ArrayList<>();
        try (Connection con = DatabaseConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setInt(1, idParticipante);
            ps.setInt(2, idParticipante);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("codigo", rs.getString("codigo"));
                    item.put("titulo", rs.getString("titulo"));
                    item.put("situacao", rs.getString("situacao"));
                    item.put("funcao", rs.getString("funcao"));
                    Date entrada = rs.getDate("data_entrada");
                    Date saida = rs.getDate("data_saida");
                    item.put("dataEntrada", entrada != null ? entrada.toLocalDate() : null);
                    item.put("dataSaida", saida != null ? saida.toLocalDate() : null);
                    lista.add(item);
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Erro ao listar projetos do participante", e);
        }
        return lista;
    }
}
