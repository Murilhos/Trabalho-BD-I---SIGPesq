package br.ufes.sigpesq.dao;

import br.ufes.sigpesq.config.DatabaseConnection;
import br.ufes.sigpesq.model.ProjetoPesquisa;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

public class ProjetoPesquisaDAO {

    /** Lista os projetos ativos, com o nome do coordenador (RF-05). */
    public List<ProjetoPesquisa> listar() {
        String sql = "SELECT p.codigo, p.id_coordenador, c.nome AS coordenador, p.titulo, p.descricao, "
                   + "p.data_inicio, p.data_termino, p.situacao, p.ativo "
                   + "FROM projeto_pesquisa p "
                   + "JOIN participante c ON c.id_participante = p.id_coordenador "
                   + "WHERE p.ativo = TRUE ORDER BY p.codigo";
        List<ProjetoPesquisa> lista = new ArrayList<>();
        try (Connection con = DatabaseConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                ProjetoPesquisa p = new ProjetoPesquisa();
                p.setCodigo(rs.getString("codigo"));
                p.setIdCoordenador(rs.getInt("id_coordenador"));
                p.setNomeCoordenador(rs.getString("coordenador"));
                p.setTitulo(rs.getString("titulo"));
                p.setDescricao(rs.getString("descricao"));
                p.setDataInicio(rs.getDate("data_inicio").toLocalDate());
                p.setDataTermino(rs.getDate("data_termino").toLocalDate());
                p.setSituacao(rs.getString("situacao"));
                p.setAtivo(rs.getBoolean("ativo"));
                lista.add(p);
            }
        } catch (SQLException e) {
            throw new RuntimeException("Erro ao listar projetos", e);
        }
        return lista;
    }

    /** Cadastra um projeto (RF-01). As regras do banco (RN-02, RN-03, RN-04, RN-10) sao reaplicadas aqui. */
    public void inserir(ProjetoPesquisa p) {
        String sql = "INSERT INTO projeto_pesquisa "
                   + "(codigo, id_coordenador, titulo, descricao, data_inicio, data_termino, situacao) "
                   + "VALUES (?, ?, ?, ?, ?, ?, ?)";
        try (Connection con = DatabaseConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setString(1, p.getCodigo());
            ps.setInt(2, p.getIdCoordenador());
            ps.setString(3, p.getTitulo());
            ps.setString(4, p.getDescricao());
            ps.setDate(5, Date.valueOf(p.getDataInicio()));
            ps.setDate(6, Date.valueOf(p.getDataTermino()));
            ps.setString(7, p.getSituacao());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw traduzir(e);
        }
    }

    /** Atualiza a situacao do projeto ao longo do ciclo de vida (RF-02). O CHECK do banco garante RN-03. */
    public void atualizarSituacao(String codigo, String situacao) {
        String sql = "UPDATE projeto_pesquisa SET situacao = ? WHERE codigo = ?";
        try (Connection con = DatabaseConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setString(1, situacao);
            ps.setString(2, codigo);
            if (ps.executeUpdate() == 0) throw new IllegalArgumentException("Projeto não encontrado.");
        } catch (SQLException e) {
            throw traduzir(e);
        }
    }

    /** Edita os dados cadastrais de um projeto de forma independente da situacao (RF-15). */
    public void atualizar(ProjetoPesquisa p) {
        String sqlCheckVinculos =
            "SELECT COUNT(*) FROM vinculo_participacao "
          + "WHERE codigo_projeto = ? "
          + "  AND (data_entrada < ? OR data_entrada > ? OR (data_saida IS NOT NULL AND data_saida > ?))";
        String sqlCheckProducoes =
            "SELECT COUNT(*) FROM producao_cientifica "
          + "WHERE codigo_projeto = ? AND ano_publicacao < YEAR(?)";
        String sql =
            "UPDATE projeto_pesquisa "
          + "SET titulo = ?, descricao = ?, data_inicio = ?, data_termino = ?, id_coordenador = ? "
          + "WHERE codigo = ? AND ativo = TRUE";

        try (Connection con = DatabaseConnection.getConnection()) {
            try (PreparedStatement ps = con.prepareStatement(sqlCheckVinculos)) {
                ps.setString(1, p.getCodigo());
                ps.setDate(2, Date.valueOf(p.getDataInicio()));
                ps.setDate(3, Date.valueOf(p.getDataTermino()));
                ps.setDate(4, Date.valueOf(p.getDataTermino()));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next() && rs.getInt(1) > 0) {
                        throw new IllegalArgumentException(
                            "RN-17: Existem vínculos de participação fora do novo período de vigência informado.");
                    }
                }
            }
            try (PreparedStatement ps = con.prepareStatement(sqlCheckProducoes)) {
                ps.setString(1, p.getCodigo());
                ps.setDate(2, Date.valueOf(p.getDataInicio()));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next() && rs.getInt(1) > 0) {
                        throw new IllegalArgumentException(
                            "RN-18: Existem produções científicas publicadas antes do novo ano de início do projeto.");
                    }
                }
            }
            try (PreparedStatement ps = con.prepareStatement(sql)) {
                ps.setString(1, p.getTitulo());
                ps.setString(2, p.getDescricao());
                ps.setDate(3, Date.valueOf(p.getDataInicio()));
                ps.setDate(4, Date.valueOf(p.getDataTermino()));
                ps.setInt(5, p.getIdCoordenador());
                ps.setString(6, p.getCodigo());
                if (ps.executeUpdate() == 0) {
                    throw new IllegalArgumentException("Projeto não encontrado.");
                }
            }
        } catch (SQLException e) {
            throw ErrosBanco.traduzir(e, "Erro ao atualizar projeto.");
        }
    }


    /** Converte erros do MySQL em mensagens que o usuario entende. */
    private RuntimeException traduzir(SQLException e) {
        if ("45000".equals(e.getSQLState())) {            // SIGNAL dos triggers
            return new IllegalArgumentException(e.getMessage());
        }
        return switch (e.getErrorCode()) {
            case 1062 -> new IllegalArgumentException("RN-04: já existe um projeto com esse código.");
            case 1452 -> new IllegalArgumentException("O coordenador informado não existe.");
            case 3819 -> new IllegalArgumentException("Os dados violam uma regra de validação do banco (ex.: datas ou situação).");
            default -> new RuntimeException("Erro ao gravar no banco", e);
        };
    }
}
